package dev.jobhuntr.extraction;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import dev.jobhuntr.ingestion.RawDocument;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;

/** "Validation and retry" scenarios, with a scripted chat model. */
class LlmExtractorTest {

	static final String VALID = """
			{"isJobPosting":true,"title":"Senior Java contractor","company":"Acme","engagement":"CONTRACT",
			 "workMode":"REMOTE","rateText":"€600/day","rateMin":600,"rateMax":600,"currency":"EUR","ratePeriod":"DAY",
			 "rateConfidence":"STATED","remoteScope":"REGION_RESTRICTED","allowedRegions":["EU"],"tzOverlap":null,
			 "skills":["java"],"summary":"Java contract","warnings":[]}""";

	final List<String> userMessages = new ArrayList<>();

	final List<Integer> maxTokens = new ArrayList<>();

	/** A reply that hit the output limit: the content is whatever was produced before the cut. */
	static final String CUT_OFF = "<cut off>";

	LlmExtractor extractor(String... replies) throws Exception {
		Deque<String> queue = new ArrayDeque<>(List.of(replies));
		ChatModel model = new ChatModel() {
			@Override
			public ChatResponse call(Prompt prompt) {
				userMessages.add(prompt.getUserMessage().getText());
				maxTokens.add(prompt.getOptions().getMaxTokens());
				String reply = queue.pop();
				if (reply.equals(CUT_OFF)) {
					return new ChatResponse(List.of(new Generation(new AssistantMessage("{\"isJobPosting\":true,\"tit"),
							ChatGenerationMetadata.builder().finishReason("length").build())));
				}
				return new ChatResponse(List.of(new Generation(new AssistantMessage(reply))));
			}
		};
		return new LlmExtractor(ChatClient.builder(model), new ClassPathResource("prompts/extract-v4.st"), "test/model");
	}

	final RawDocument doc = RawDocument.of("hn", "1", "https://example.test", Instant.now(), "text/html",
			"<p>Senior Java contractor, 6 months, €600/day, remote within EU</p>");

	@Test
	void retrySucceedsAfterInvalidJson() throws Exception {
		LlmExtractor.Outcome o = extractor("this is not json", VALID).extract(doc);
		assertThat(o.ok()).isTrue();
		assertThat(o.attempts()).isEqualTo(2);
		assertThat(o.posting().rateMin()).isEqualTo(600.0);
		assertThat(userMessages.get(1)).contains("Your previous answer was invalid");
	}

	@Test
	void validationErrorIsFedBackAndSecondFailureIsReported() throws Exception {
		String badRange = VALID.replace("\"rateMin\":600", "\"rateMin\":900");
		LlmExtractor.Outcome o = extractor(badRange, badRange).extract(doc);
		assertThat(o.ok()).isFalse();
		assertThat(o.error()).contains("rateMin > rateMax");
		assertThat(userMessages.get(1)).contains("rateMin > rateMax");
	}

	@Test
	void failedCallIsRetryable() throws Exception {
		ChatModel down = new ChatModel() {
			@Override
			public ChatResponse call(Prompt prompt) {
				throw new IllegalStateException("429 Too Many Requests");
			}
		};
		LlmExtractor.Outcome o = new LlmExtractor(ChatClient.builder(down), new ClassPathResource("prompts/extract-v4.st"),
				"test/model")
			.extract(doc);
		assertThat(o.ok()).isFalse();
		assertThat(o.retryable()).isTrue();
		assertThat(o.settingsError()).isFalse();
		assertThat(o.error()).contains("429");
	}

	@Test
	void rejectedKeyIsASettingsErrorNotTemporary() throws Exception {
		ChatModel expired = new ChatModel() {
			@Override
			public ChatResponse call(Prompt prompt) {
				throw (RuntimeException) LlmFailureTest.status(401);
			}
		};
		LlmExtractor.Outcome o = new LlmExtractor(ChatClient.builder(expired),
				new ClassPathResource("prompts/extract-v4.st"), "test/model")
			.extract(doc);
		assertThat(o.ok()).isFalse();
		assertThat(o.retryable()).isTrue(); // the document is kept for the run after the fix
		assertThat(o.settingsError()).isTrue();
		assertThat(o.error()).contains("OPENROUTER_API_KEY").doesNotContain("temporary");
	}

	@Test
	void cutOffAnswerIsReportedAsSuchAndRetried() throws Exception {
		LlmExtractor.Outcome o = extractor(CUT_OFF, VALID).extract(doc);
		assertThat(o.ok()).isTrue();
		assertThat(o.attempts()).isEqualTo(2);
		assertThat(userMessages.get(1)).contains("cut off at the 4000-token output limit");
		assertThat(maxTokens).containsOnly(LlmExtractor.MAX_OUTPUT_TOKENS);
	}

	@Test
	void cutOffTwiceFailsWithAClearError() throws Exception {
		LlmExtractor.Outcome o = extractor(CUT_OFF, CUT_OFF).extract(doc);
		assertThat(o.ok()).isFalse();
		assertThat(o.retryable()).isFalse();
		assertThat(o.error()).startsWith("answer was cut off");
	}

	@Test
	void invalidAnswerTwiceIsNotRetryable() throws Exception {
		assertThat(extractor("nope", "still nope").extract(doc).retryable()).isFalse();
	}

	@Test
	void valueOutsideAnEnumIsTreatedAsNotStated() throws Exception {
		String noRate = VALID.replace("\"rateText\":\"€600/day\",\"rateMin\":600,\"rateMax\":600,\"currency\":\"EUR\",\"ratePeriod\":\"DAY\"",
				"\"rateText\":null,\"rateMin\":null,\"rateMax\":null,\"currency\":null,\"ratePeriod\":\"UNKNOWN\"")
			.replace("\"rateConfidence\":\"STATED\"", "\"rateConfidence\":\"NONE\"")
			.replace("\"workMode\":\"REMOTE\"", "\"workMode\":\"FLEXIBLE\"");
		LlmExtractor.Outcome o = extractor("```json\n" + noRate + "\n```").extract(doc);
		assertThat(o.ok()).isTrue();
		assertThat(o.attempts()).isEqualTo(1);
		assertThat(o.posting().ratePeriod()).isNull();
		assertThat(o.posting().workMode()).isEqualTo(dev.jobhuntr.domain.WorkMode.UNKNOWN);
		assertThat(o.posting().warnings()).anyMatch(w -> w.startsWith("ratePeriod \"UNKNOWN\""))
			.anyMatch(w -> w.startsWith("workMode \"FLEXIBLE\""));
	}

	@Test
	void enumValuesInAnotherCaseAreAccepted() throws Exception {
		LlmExtractor.Outcome o = extractor(VALID.replace("\"DAY\"", "\"day\"")).extract(doc);
		assertThat(o.ok()).isTrue();
		assertThat(o.posting().ratePeriod()).isEqualTo(ExtractedPosting.RatePeriod.DAY);
		assertThat(o.posting().warnings()).isEmpty();
	}

	@Test
	void aRateWithAnUnknownPeriodStillFailsValidation() throws Exception {
		String bad = VALID.replace("\"ratePeriod\":\"DAY\"", "\"ratePeriod\":\"SPRINT\"");
		LlmExtractor.Outcome o = extractor(bad, VALID).extract(doc);
		assertThat(o.ok()).isTrue();
		assertThat(o.attempts()).isEqualTo(2);
		assertThat(userMessages.get(1)).contains("a rate needs currency and ratePeriod");
	}

	@Test
	void versionCombinesPromptAndModel() throws Exception {
		assertThat(extractor().version()).isEqualTo("extract-v4/test/model");
	}

}
