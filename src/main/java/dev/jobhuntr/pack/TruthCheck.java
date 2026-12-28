package dev.jobhuntr.pack;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.jobhuntr.normalise.SkillNormaliser;

/**
 * Checks a drafted role and cover note before they are written (design D6): the length limits, and that
 * every canonical skill the text mentions also appears in the user's own material (profile snapshot and
 * profile.yaml). A skill the job asks for but the material never mentions is the typical invented claim.
 *
 * <p>
 * The skills looked for are the alias table's vocabulary plus the job's own canonical skills, so a skill
 * such as Rust that is only in the posting is still caught. Some skills are also everyday words: the
 * table's "go", "rest", "react", ... and any job-only skill made of plain words ("rust", "communication").
 * In the drafted text these count only when written with a capital ("Go", "REST", "Rust"), wherever they
 * appear, since a role or a list ("Stack: Go, Kafka") is where claims are made. The same rule applies to
 * the material, so "the rest of the team" there does not support REST. Otherwise the material is
 * matched in any case.
 */
public final class TruthCheck {

	public static final int MAX_ROLE_CHARS = 60;

	public static final int MAX_NOTE_WORDS = 120;

	/** Forms in the alias table that are also everyday words: they count only when capitalised. */
	private static final Set<String> EVERYDAY = Set.of("go", "rest", "spring", "elastic", "node", "react", "spark",
			"rails", "ts", "tf", "py");

	private static final Pattern PLAIN_WORDS = Pattern.compile("[a-z]+(?: [a-z]+)*");

	private final Map<String, Set<String>> vocabulary;

	/**
	 * What may back up a claim: free text (the snapshot, the headlines), where everyday words need a
	 * capital, and skills the user declared (profile.yaml {@code core_skills}), matched by canonical name
	 * in any case.
	 */
	public record Material(String text, Collection<String> skills) {

		public Material {
			text = text == null ? "" : text;
			skills = skills == null ? List.of() : List.copyOf(skills);
		}

	}

	private final SkillNormaliser normaliser;

	public TruthCheck(SkillNormaliser normaliser) {
		this.normaliser = normaliser;
		this.vocabulary = normaliser.vocabulary();
	}

	/** Problems with a drafted role and note; empty when both may be written. */
	public List<String> check(String role, String note, int maxRoleChars, Collection<String> jobSkills,
			Material material) {
		List<String> problems = new ArrayList<>(roleProblems(role, maxRoleChars));
		problems.addAll(noteProblems(note));
		problems.addAll(skillProblems(role, note, jobSkills, material));
		return problems;
	}

	/**
	 * @param maxRoleChars the length of the variant's own role (design D6b), at most {@link #MAX_ROLE_CHARS}
	 */
	public static List<String> roleProblems(String role, int maxRoleChars) {
		List<String> problems = new ArrayList<>();
		if (role == null || role.isBlank()) {
			problems.add("the role is missing");
			return problems;
		}
		String r = role.strip();
		int limit = Math.min(MAX_ROLE_CHARS, maxRoleChars);
		if (r.contains("|")) {
			problems.add("the role must not contain \"|\"");
		}
		if (r.lines().count() > 1) {
			problems.add("the role must be one line");
		}
		if (r.length() > limit) {
			problems.add("the role \"" + r + "\" is " + r.length() + " characters; it must be at most " + limit);
		}
		return problems;
	}

	public static List<String> noteProblems(String note) {
		if (note == null || note.isBlank()) {
			return List.of("the cover note is missing");
		}
		int words = words(note);
		return words > MAX_NOTE_WORDS
				? List.of("the cover note is " + words + " words; it must be at most " + MAX_NOTE_WORDS)
				: List.of();
	}

	static int words(String text) {
		String t = text.strip();
		return t.isEmpty() ? 0 : t.split("\\s+").length;
	}

	/** One problem per skill the role or note mentions that the material does not. */
	public List<String> skillProblems(String role, String note, Collection<String> jobSkills, Material material) {
		List<String> problems = new ArrayList<>();
		for (String skill : unsupported(nz(role) + "\n" + nz(note), jobSkills, material)) {
			problems.add("it mentions " + skill + ", which the CV snapshot and profile do not mention");
		}
		return problems;
	}

	/**
	 * Skills mentioned in {@code text} but not in {@code material}, each as written in the text (first
	 * occurrence), in order of appearance.
	 */
	List<String> unsupported(String text, Collection<String> jobSkills, String material) {
		return unsupported(text, jobSkills, new Material(material, List.of()));
	}

	public List<String> unsupported(String text, Collection<String> jobSkills, Material material) {
		Set<String> declared = new java.util.HashSet<>();
		material.skills().forEach(s -> declared.add(normaliser.canonical(s)));
		Map<Integer, String> found = new java.util.TreeMap<>();
		for (var e : forms(jobSkills).entrySet()) {
			boolean jobOnly = !vocabulary.containsKey(e.getKey());
			Integer at = null;
			String as = null;
			for (String form : e.getValue()) {
				Matcher m = find(form, jobOnly, text);
				if (m != null && (at == null || m.start() < at)) {
					at = m.start();
					as = m.group();
				}
			}
			if (at != null && !declared.contains(e.getKey()) && !supported(e.getValue(), jobOnly, material.text())) {
				found.put(at, as);
			}
		}
		return List.copyOf(new LinkedHashSet<>(found.values()));
	}

	private Map<String, Set<String>> forms(Collection<String> jobSkills) {
		Map<String, Set<String>> forms = new LinkedHashMap<>();
		vocabulary.forEach((canonical, f) -> forms.put(canonical, new TreeSet<>(f)));
		if (jobSkills != null) {
			for (String s : jobSkills) {
				if (s == null || s.isBlank()) {
					continue;
				}
				String canonical = normaliser.canonical(s);
				forms.computeIfAbsent(canonical, c -> new TreeSet<>(Set.of(c)))
					.add(s.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " "));
			}
		}
		return forms;
	}

	/**
	 * The same rule on both sides: an everyday word in the material ("the rest of the team") does not
	 * support the skill (REST) any more than it would claim it in the note.
	 */
	private static boolean supported(Set<String> forms, boolean jobOnly, String material) {
		if (material.isBlank()) {
			return false;
		}
		for (String form : forms) {
			if (find(form, jobOnly, material) != null) {
				return true;
			}
		}
		return false;
	}

	/** The first mention of {@code form} in {@code text}, or null. */
	private static Matcher find(String form, boolean jobOnly, String text) {
		boolean capitalOnly = EVERYDAY.contains(form) || (jobOnly && PLAIN_WORDS.matcher(form).matches());
		Matcher m = bounded(Pattern.quote(form)).matcher(text);
		while (m.find()) {
			if (!capitalOnly || Character.isUpperCase(m.group().charAt(0))) {
				return m;
			}
		}
		return null;
	}

	/**
	 * A form not inside a longer word or name: "java" is not in "javascript", "c" not in "c++", "js" not
	 * in "node.js".
	 */
	private static Pattern bounded(String quoted) {
		return Pattern.compile("(?<![\\p{L}\\p{N}_.])" + quoted + "(?![\\p{L}\\p{N}_+#])",
				Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	}

	private static String nz(String s) {
		return s == null ? "" : s;
	}

}
