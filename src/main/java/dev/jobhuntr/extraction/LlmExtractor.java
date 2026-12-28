package dev.jobhuntr.extraction;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import dev.jobhuntr.domain.Engagement;
import dev.jobhuntr.domain.WorkMode;
import dev.jobhuntr.ingestion.RawDocument;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * LLM extractor (design D4): prompt-based structured output via BeanOutputConverter, validation, and
 * one retry with the error fed back. The model comes from {@code spring.ai.openai.chat.options.model}
 * (env JOBHUNTR_EXTRACTION_MODEL).
 */
@Component
public class LlmExtractor implements Extractor {

	public static final String PROMPT_VERSION = "extract-v4";

	private static final int MAX_INPUT_CHARS = 12_000;

	/**
	 * Output budget per call. Haiku 5.5 averages about 1100 output tokens per posting in the
	 * extraction eval, and a long posting hit the old limit of 1500 on both attempts. Only the tokens
	 * actually used are billed, so the higher limit costs nothing on normal postings.
	 */
	static final int MAX_OUTPUT_TOKENS = 4000;

	private final ChatClient chat;

	private final String systemTemplate;

	private final BeanOutputConverter<ExtractedPosting> converter = new BeanOutputConverter<>(ExtractedPosting.class);

	private final String model;

	private static final JsonMapper JSON = JsonMapper.builder().build();

	/** Enum fields of {@link ExtractedPosting}, with the value that means "not stated" (null if none). */
	private static final Map<String, EnumField> ENUM_FIELDS = Map.of(
			"engagement", new EnumField(Engagement.class, "UNKNOWN"),
			"workMode", new EnumField(WorkMode.class, "UNKNOWN"),
			"ratePeriod", new EnumField(ExtractedPosting.RatePeriod.class, null),
			"rateConfidence", new EnumField(ExtractedPosting.RateConfidence.class, null),
			"remoteScope", new EnumField(ExtractedPosting.RemoteScope.class, null));

	private record EnumField(Class<? extends Enum<?>> type, String notStated) {
	}

	public LlmExtractor(ChatClient.Builder builder,
			@Value("classpath:prompts/" + PROMPT_VERSION + ".st") Resource prompt,
			@Value("${spring.ai.openai.chat.options.model}") String model) throws java.io.IOException {
		this.chat = builder.build();
		this.systemTemplate = prompt.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
		this.model = model;
	}

	@Override
	public String version() {
		return PROMPT_VERSION + "/" + model;
	}

	@Override
	public Outcome extract(RawDocument doc) {
		return extract(doc, model);
	}

	/**
	 * @param retryable the call itself failed (rate limit, server error, timeout, network, or a settings
	 * error): the document is worth trying again in a later run, unlike an answer that was invalid twice
	 * @param settingsError the call failed because of a setting (key, credits, model), so no other call
	 * in this run can succeed either ({@link LlmFailure})
	 */
	public record Outcome(ExtractedPosting posting, int attempts, String error, long promptTokens,
			long completionTokens, long millis, boolean retryable, boolean settingsError) {

		public Outcome(ExtractedPosting posting, int attempts, String error, long promptTokens, long completionTokens,
				long millis) {
			this(posting, attempts, error, promptTokens, completionTokens, millis, false, false);
		}

		public Outcome(ExtractedPosting posting, int attempts, String error, long promptTokens, long completionTokens,
				long millis, boolean retryable) {
			this(posting, attempts, error, promptTokens, completionTokens, millis, retryable, false);
		}

		public boolean ok() {
			return posting != null;
		}
	}

	public Outcome extract(RawDocument doc, String model) {
		String system = new PromptTemplate(systemTemplate).render(Map.of("source", doc.source())) + "\n\n"
				+ converter.getFormat();
		String text = ExtractionInput.toText(doc);
		if (text.length() > MAX_INPUT_CHARS) {
			text = text.substring(0, MAX_INPUT_CHARS);
		}
		long start = System.currentTimeMillis();
		long in = 0;
		long out = 0;
		String error = null;
		String user = "Document:\n<<<\n" + text + "\n>>>";
		for (int attempt = 1; attempt <= 2; attempt++) {
			String userMsg = (error == null) ? user
					: user + "\n\nYour previous answer was invalid: " + error
							+ "\nReturn only the corrected JSON object.";
			ChatResponse resp;
			try {
				resp = chat.prompt()
					.system(system)
					.user(userMsg)
					.options(OpenAiChatOptions.builder().model(model).temperature(0.0).maxTokens(MAX_OUTPUT_TOKENS))
					.call()
					.chatResponse();
			}
			catch (RuntimeException e) {
				// The request failed (the SDK has already retried transient HTTP errors): try in a later run,
				// after the user has fixed the setting when it was a settings error.
				LlmFailure f = LlmFailure.of(e);
				return new Outcome(null, attempt, f.message(), in, out, System.currentTimeMillis() - start, true,
						f.settings());
			}
			try {
				Usage usage = resp.getMetadata().getUsage();
				if (usage != null) {
					in += nz(usage.getPromptTokens());
					out += nz(usage.getCompletionTokens());
				}
				if ("length".equalsIgnoreCase(resp.getResult().getMetadata().getFinishReason())) {
					// Cut off mid-answer: say so, rather than reporting the JSON parse error it causes.
					error = "answer was cut off at the " + MAX_OUTPUT_TOKENS
							+ "-token output limit; keep the JSON short (summary, skills and warnings especially)";
					continue;
				}
				String content = resp.getResult().getOutput().getText();
				ExtractedPosting p = converter.convert(cleanEnums(content));
				List<String> problems = validate(p);
				if (problems.isEmpty()) {
					return new Outcome(BoardLocation.apply(doc, p), attempt, null, in, out, System.currentTimeMillis() - start);
				}
				error = String.join("; ", problems);
			}
			catch (RuntimeException e) {
				error = e.getClass().getSimpleName() + ": " + abbreviate(String.valueOf(e.getMessage()), 300);
			}
		}
		return new Outcome(null, 2, error, in, out, System.currentTimeMillis() - start);
	}

	/**
	 * Spec "Validation and retry": an enum value outside the allowed set (e.g. ratePeriod "UNKNOWN")
	 * is treated as not stated, with a warning, rather than failing the whole document. Case is
	 * forgiven. Anything that isn't a JSON object is returned unchanged for the converter to report.
	 */
	static String cleanEnums(String content) {
		if (content == null) {
			return null;
		}
		int from = content.indexOf('{');
		int to = content.lastIndexOf('}');
		if (from < 0 || to < from) {
			return content;
		}
		JsonNode root;
		try {
			root = JSON.readTree(content.substring(from, to + 1));
		}
		catch (RuntimeException e) {
			return content;
		}
		if (!(root instanceof ObjectNode obj)) {
			return content;
		}
		List<String> notes = new ArrayList<>();
		boolean[] changed = { false };
		ENUM_FIELDS.forEach((field, spec) -> {
			JsonNode v = obj.get(field);
			if (v == null || v.isNull()) {
				return;
			}
			String text = v.isString() ? v.stringValue().trim() : v.toString();
			for (Enum<?> c : spec.type().getEnumConstants()) {
				if (c.name().equalsIgnoreCase(text)) {
					if (!c.name().equals(text) || !v.isString()) {
						obj.put(field, c.name());
						changed[0] = true;
					}
					return;
				}
			}
			if (spec.notStated() == null) {
				obj.putNull(field);
			}
			else {
				obj.put(field, spec.notStated());
			}
			notes.add(field + " \"" + abbreviate(text, 40) + "\" is not an allowed value; treated as not stated");
		});
		if (notes.isEmpty() && !changed[0]) {
			return content;
		}
		if (!notes.isEmpty()) {
			JsonNode w = obj.get("warnings");
			ArrayNode warnings = w instanceof ArrayNode a ? a : obj.putArray("warnings");
			notes.forEach(warnings::add);
		}
		return JSON.writeValueAsString(obj);
	}

	static List<String> validate(ExtractedPosting p) {
		List<String> problems = new ArrayList<>();
		if (p == null) {
			problems.add("empty response");
			return problems;
		}
		if (!p.isJobPosting()) {
			return problems;
		}
		if (p.engagement() == null) problems.add("engagement is required");
		if (p.workMode() == null) problems.add("workMode is required");
		if (p.remoteScope() == null) problems.add("remoteScope is required");
		if (p.rateConfidence() == null) problems.add("rateConfidence is required");
		if (p.rateMin() != null && p.rateMax() != null && p.rateMin() > p.rateMax()) problems.add("rateMin > rateMax");
		boolean hasRate = p.rateMin() != null || p.rateMax() != null;
		if (hasRate && (p.currency() == null || p.ratePeriod() == null)) problems.add("a rate needs currency and ratePeriod");
		if (p.title() == null || p.title().isBlank()) problems.add("title is required");
		if (p.currency() != null && !p.currency().matches("[A-Za-z]{3}")) problems.add("currency must be an ISO 4217 code");
		if (p.summary() != null && p.summary().length() > 200) problems.add("summary longer than 200 characters");
		return problems;
	}

	private static long nz(Integer v) {
		return v == null ? 0 : v;
	}

	private static String abbreviate(String s, int max) {
		return s.length() <= max ? s : s.substring(0, max) + "...";
	}

}
