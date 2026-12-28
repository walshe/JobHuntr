package dev.jobhuntr.pack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import dev.jobhuntr.extraction.LlmFailure;
import dev.jobhuntr.normalise.SkillNormaliser;
import dev.jobhuntr.profile.CandidateProfile;
import dev.jobhuntr.profile.CvVariant;
import dev.jobhuntr.store.JobDetails;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Drafts the headline's role and the cover note with one LLM call (design D6), checks them with
 * {@link TruthCheck}, and retries once with the problems listed. If the retry fails too, the draft has
 * no role and no note: the CV keeps the variant's original headline and no note is written, and the
 * warnings say why. A failed call is not retried.
 */
@Component
public class PackDrafter {

	public static final String PROMPT_VERSION = "application-v1";

	static final int MAX_OUTPUT_TOKENS = 1000;

	static final int MAX_DESCRIPTION_CHARS = 4000;

	static final int MAX_SNAPSHOT_CHARS = 40_000;

	private static final JsonMapper JSON = JsonMapper.builder().build();

	/** The job as the drafter sees it. */
	public record Job(String title, String company, List<String> skills, String description) {

		public Job {
			skills = skills == null ? List.of() : List.copyOf(skills);
		}

		public static Job of(JobDetails.Detail d) {
			String text = d.description() != null && !d.description().isBlank() ? d.description() : d.summary();
			return new Job(d.title(), d.company(), d.skills(), text);
		}

	}

	/**
	 * @param headline the chosen variant's headline, as configured
	 * @param snapshot the profile snapshot's text, or null when there is none
	 */
	public record Input(Job job, String headline, String snapshot, CandidateProfile profile) {

		/** The longest role that keeps the headline no longer than the original (design D6b). */
		int maxRoleChars() {
			return Math.min(TruthCheck.MAX_ROLE_CHARS, HeadlineEditor.role(headline).length());
		}

		/**
		 * What may back up a claim: the snapshot, the core skills and the variants' headlines. The notes
		 * and variant descriptions are left out, like {@code avoid}: they may name a skill the user lacks
		 * ("learning Rust", "for Rust roles").
		 */
		TruthCheck.Material material() {
			StringBuilder b = new StringBuilder();
			if (snapshot != null) {
				b.append(snapshot).append('\n');
			}
			List<String> skills = List.of();
			if (profile != null) {
				skills = profile.coreSkills();
				for (CvVariant v : profile.cvVariants().entries()) {
					if (v.headline() != null) {
						b.append(v.headline()).append('\n');
					}
				}
			}
			return new TruthCheck.Material(b.toString(), skills);
		}

	}

	/**
	 * @param role the drafted role, or null to keep the variant's original headline
	 * @param coverNote the drafted note, or null when none is to be written
	 */
	public record Draft(String role, String coverNote, int attempts, List<String> warnings, String promptVersion,
			String model) {

		public Draft {
			warnings = List.copyOf(warnings);
		}

		/** Whether the CV gets a new role; without one it keeps the variant's original headline. */
		public boolean hasRole() {
			return role != null;
		}

		/** Whether a cover note is to be written. Independent of {@link #hasRole()} after a redraft. */
		public boolean hasNote() {
			return coverNote != null;
		}

	}

	/** One chat call: the model's raw text answer. Throws when the call itself fails. */
	@FunctionalInterface
	interface Model {

		String call(String system, String user);

	}

	private final Model model;

	private final String system;

	private final String modelName;

	private final TruthCheck check;

	@Autowired
	public PackDrafter(ChatClient.Builder builder,
			@Value("classpath:prompts/" + PROMPT_VERSION + ".st") Resource prompt,
			@Value("${spring.ai.openai.chat.options.model}") String modelName, SkillNormaliser normaliser)
			throws IOException {
		this(chat(builder.build(), modelName), prompt.getContentAsString(StandardCharsets.UTF_8), modelName,
				new TruthCheck(normaliser));
	}

	PackDrafter(Model model, String system, String modelName, TruthCheck check) {
		this.model = model;
		this.system = system;
		this.modelName = modelName;
		this.check = check;
	}

	private static Model chat(ChatClient chat, String modelName) {
		return (system, user) -> chat.prompt()
			.system(system)
			.user(user)
			.options(OpenAiChatOptions.builder().model(modelName).temperature(0.3).maxTokens(MAX_OUTPUT_TOKENS))
			.call()
			.content();
	}

	/** Drafts a role and note, retrying once on failed checks. */
	public Draft draft(Input in) {
		return draft(in, true);
	}

	/**
	 * @param noteWanted false when the note is supplied (prepare_application): only the role is checked
	 * and the drafted note is dropped
	 */
	public Draft draft(Input in, boolean noteWanted) {
		List<String> warnings = new ArrayList<>();
		String user = userMessage(in, in.maxRoleChars(), warnings);
		List<String> problems = List.of();
		for (int attempt = 1; attempt <= 2; attempt++) {
			String message = problems.isEmpty() ? user
					: user + "\n\nYour previous answer had these problems: " + String.join("; ", problems)
							+ ".\nReturn only the corrected JSON object.";
			String answer;
			try {
				answer = model.call(system, message);
			}
			catch (RuntimeException e) {
				warnings.add("Could not draft the headline and cover note (LLM call failed: " + describe(e)
						+ "); the CV keeps its original headline and no cover note was written.");
				return new Draft(null, null, attempt, warnings, PROMPT_VERSION, modelName);
			}
			Parsed p = parse(answer);
			if (p.problem() != null) {
				problems = List.of(p.problem());
			}
			else if (noteWanted) {
				problems = check.check(p.role(), p.note(), in.maxRoleChars(), in.job().skills(), in.material());
			}
			else {
				problems = new ArrayList<>(TruthCheck.roleProblems(p.role(), in.maxRoleChars()));
				problems.addAll(check.skillProblems(p.role(), null, in.job().skills(), in.material()));
			}
			if (problems.isEmpty()) {
				return new Draft(p.role(), noteWanted ? signed(p.note(), in.profile()) : null, attempt, warnings,
						PROMPT_VERSION, modelName);
			}
		}
		warnings.add(noteWanted
				? "The drafted headline and cover note failed the checks twice, so the CV keeps its original "
						+ "headline and no cover note was written: " + String.join("; ", problems) + "."
				: "The drafted role failed the checks twice, so the CV keeps its original headline: "
						+ String.join("; ", problems) + ".");
		return new Draft(null, null, 2, warnings, PROMPT_VERSION, modelName);
	}

	/**
	 * Drafts the role once more after the rendered CV failed the layout check (design D6b), keeping the
	 * previous note. If the new role fails its checks too, the draft keeps the original headline.
	 */
	public Draft redraftRole(Input in, Draft previous, String layoutProblem) {
		if (!previous.hasRole()) {
			return previous; // already the original headline: nothing to redraft
		}
		List<String> warnings = new ArrayList<>(previous.warnings());
		// Shorter than the role that did not fit: an equally long role would likely fail the same way.
		int limit = Math.min(in.maxRoleChars(), previous.role().strip().length() - 1);
		String user = userMessage(in, limit, new ArrayList<>()) + "\n\nThe role \"" + data(previous.role())
				+ "\" did not fit the CV's layout: " + layoutProblem + ". Suggest a shorter role, at most " + limit
				+ " characters. Return only the JSON object; the cover note may stay as it was.";
		int attempts = previous.attempts() + 1;
		String answer;
		try {
			answer = model.call(system, user);
		}
		catch (RuntimeException e) {
			warnings.add("Could not redraft the role after " + layoutProblem + " (LLM call failed: " + describe(e)
					+ "); the CV keeps its original headline.");
			return new Draft(null, previous.coverNote(), attempts, warnings, PROMPT_VERSION, modelName);
		}
		Parsed p = parse(answer);
		List<String> problems = new ArrayList<>();
		if (p.problem() != null) {
			problems.add(p.problem());
		}
		else {
			problems.addAll(TruthCheck.roleProblems(p.role(), limit));
			problems.addAll(check.skillProblems(p.role(), null, in.job().skills(), in.material()));
			if (p.role() != null && p.role().strip().equalsIgnoreCase(previous.role().strip())) {
				problems.add("the role was not changed");
			}
		}
		if (!problems.isEmpty()) {
			warnings.add("The drafted role did not fit (" + layoutProblem + ") and the redrafted role failed the "
					+ "checks (" + String.join("; ", problems) + "), so the CV keeps its original headline.");
			return new Draft(null, previous.coverNote(), attempts, warnings, PROMPT_VERSION, modelName);
		}
		return new Draft(p.role(), previous.coverNote(), attempts, warnings, PROMPT_VERSION, modelName);
	}

	/**
	 * Checks a note supplied through prepare_application: it is written as given, and the problems are
	 * returned as warnings.
	 */
	public List<String> checkSupplied(Input in, String note) {
		List<String> warnings = new ArrayList<>();
		for (String problem : TruthCheck.noteProblems(note)) {
			warnings.add("Supplied cover note: " + problem + ".");
		}
		for (String problem : check.skillProblems(null, note, in.job().skills(), in.material())) {
			warnings.add("Supplied cover note: " + problem + ".");
		}
		return warnings;
	}

	String userMessage(Input in, int roleLimit, List<String> warnings) {
		Job job = in.job();
		StringBuilder b = new StringBuilder();
		b.append("Job title: ").append(data(job.title())).append('\n');
		b.append("Company: ").append(data(job.company())).append('\n');
		b.append("Skills the job asks for: ").append(data(String.join(", ", job.skills()))).append('\n');
		b.append("Job description:\n<<<\n").append(data(cut(nz(job.description()), MAX_DESCRIPTION_CHARS)))
			.append("\n>>>\n\n");
		b.append("The CV's current headline: ").append(data(in.headline().strip())).append('\n');
		b.append("Its role, to be replaced: ").append(data(HeadlineEditor.role(in.headline()))).append('\n');
		b.append("The new role must be at most ").append(roleLimit).append(" characters.\n");
		CandidateProfile profile = in.profile();
		if (profile != null && profile.name() != null) {
			b.append("Candidate's name: ").append(data(profile.name())).append('\n');
		}
		b.append("\nCandidate's material:\n<<<\n");
		String snapshot = in.snapshot();
		if (snapshot != null && snapshot.length() > MAX_SNAPSHOT_CHARS) {
			warnings.add("The profile snapshot is longer than " + MAX_SNAPSHOT_CHARS
					+ " characters; only its start was used for drafting.");
			snapshot = snapshot.substring(0, MAX_SNAPSHOT_CHARS);
		}
		if (snapshot != null) {
			b.append(data(snapshot.strip())).append("\n\n");
		}
		if (profile != null) {
			if (!profile.coreSkills().isEmpty()) {
				b.append("Core skills: ").append(data(String.join(", ", profile.coreSkills()))).append('\n');
			}
			if (profile.notes() != null && !profile.notes().isBlank()) {
				b.append("Notes: ").append(data(profile.notes().strip())).append('\n');
			}
		}
		b.append(">>>");
		return b.toString();
	}

	/**
	 * The note ending with the candidate's name on its own line: the prompt asks for it, but a model may
	 * leave it out. Unchanged when there is no name, or when one of the last two non-blank lines already
	 * names the candidate (the full name or the first name as a word, any case or punctuation), so a
	 * sign-off such as "Best,\nAlex" or "- Alex Example." is never doubled.
	 */
	static String signed(String note, CandidateProfile profile) {
		if (note == null || profile == null || profile.name() == null || profile.name().isBlank()) {
			return note;
		}
		String name = profile.name().strip();
		String body = note.stripTrailing();
		List<String> lines = body.lines().filter(l -> !l.isBlank()).toList();
		String first = name.split("\\s+")[0];
		java.util.regex.Pattern named = java.util.regex.Pattern.compile("(?<![\\p{L}\\p{N}])(?:"
				+ java.util.regex.Pattern.quote(name) + "|" + java.util.regex.Pattern.quote(first) + ")(?![\\p{L}\\p{N}])",
				java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE);
		for (int i = Math.max(0, lines.size() - 2); i < lines.size(); i++) {
			if (named.matcher(lines.get(i)).find()) {
				return note;
			}
		}
		return body + "\n\n" + name;
	}

	record Parsed(String role, String note, String problem) {
	}

	static Parsed parse(String answer) {
		if (answer == null) {
			return new Parsed(null, null, "the answer was empty");
		}
		int from = answer.indexOf('{');
		int to = answer.lastIndexOf('}');
		if (from < 0 || to < from) {
			return new Parsed(null, null, "the answer was not a JSON object");
		}
		JsonNode root;
		try {
			root = JSON.readTree(answer.substring(from, to + 1));
		}
		catch (RuntimeException e) {
			return new Parsed(null, null, "the answer was not valid JSON");
		}
		String role = text(root, "role");
		String note = text(root, "cover_note");
		return new Parsed(role == null ? null : role.strip(), note == null ? null : note.strip(), null);
	}

	private static String text(JsonNode root, String field) {
		JsonNode v = root.get(field);
		return v != null && v.isString() ? v.stringValue() : null;
	}

	/** Text placed in the prompt, unable to open or close a {@code <<< >>>} data fence. */
	static String data(String s) {
		return nz(s).replaceAll("<{3,}", "<<").replaceAll(">{3,}", ">>");
	}

	private static String cut(String s, int max) {
		return s.length() <= max ? s : s.substring(0, max) + " …";
	}

	private static String nz(String s) {
		return s == null ? "" : s;
	}

	/** The shared wording, so a key problem reads the same here as in extraction (llm-key-errors D4). */
	private static String describe(RuntimeException e) {
		LlmFailure f = LlmFailure.of(e);
		return f.settings() ? f.message() : f.message().replaceFirst("^LLM call failed: ", "");
	}

}
