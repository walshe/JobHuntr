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
 * such as Rust that is only in the posting is still caught. A few skills are also everyday words ("go",
 * "rest", "spring", "elastic", "node"); in the drafted text these count only in their technical spelling
 * ("Go", "REST", ...) and not at the start of a sentence. Material is matched leniently, in any case: a
 * false "supported" lets a sentence through, while a false "unsupported" would drop a good note.
 */
public final class TruthCheck {

	public static final int MAX_ROLE_CHARS = 60;

	public static final int MAX_NOTE_WORDS = 120;

	/** Everyday words that are also skills, with the spelling that marks the skill. */
	private static final Map<String, String> AMBIGUOUS = Map.of("go", "Go", "rest", "REST", "spring", "Spring",
			"elastic", "Elastic", "node", "Node");

	private final Map<String, Set<String>> vocabulary;

	private final SkillNormaliser normaliser;

	public TruthCheck(SkillNormaliser normaliser) {
		this.normaliser = normaliser;
		this.vocabulary = normaliser.vocabulary();
	}

	/** Problems with a drafted role and note; empty when both may be written. */
	public List<String> check(String role, String note, int maxRoleChars, Collection<String> jobSkills,
			String material) {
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
	public List<String> skillProblems(String role, String note, Collection<String> jobSkills, String material) {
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
	public List<String> unsupported(String text, Collection<String> jobSkills, String material) {
		Map<Integer, String> found = new java.util.TreeMap<>();
		Map<String, Set<String>> forms = forms(jobSkills);
		for (var e : forms.entrySet()) {
			Integer at = null;
			String as = null;
			for (String form : e.getValue()) {
				Matcher m = inText(form).matcher(text);
				while (m.find()) {
					if (AMBIGUOUS.containsKey(form) && atSentenceStart(text, m.start())) {
						continue;
					}
					if (at == null || m.start() < at) {
						at = m.start();
						as = m.group();
					}
					break;
				}
			}
			if (at != null && !supported(e.getValue(), material)) {
				found.put(at, as);
			}
		}
		Set<String> out = new LinkedHashSet<>(found.values());
		return List.copyOf(out);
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
					.add(s.strip().toLowerCase(Locale.ROOT));
			}
		}
		return forms;
	}

	private static boolean supported(Set<String> forms, String material) {
		if (material == null || material.isBlank()) {
			return false;
		}
		for (String form : forms) {
			if (bounded(Pattern.quote(form), true).matcher(material).find()) {
				return true;
			}
		}
		return false;
	}

	private static Pattern inText(String form) {
		String spelled = AMBIGUOUS.get(form);
		return spelled != null ? bounded(Pattern.quote(spelled), false) : bounded(Pattern.quote(form), true);
	}

	/** A form not inside a longer word: "java" does not match "javascript", "c" does not match "c++". */
	private static Pattern bounded(String quoted, boolean ignoreCase) {
		return Pattern.compile("(?<![\\p{L}\\p{N}_])" + quoted + "(?![\\p{L}\\p{N}_+#])",
				ignoreCase ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0);
	}

	/** Whether only whitespace separates {@code at} from the start of the text, a sentence or a list item. */
	private static boolean atSentenceStart(String text, int at) {
		int i = at - 1;
		boolean newline = false;
		while (i >= 0 && Character.isWhitespace(text.charAt(i))) {
			newline |= text.charAt(i) == '\n';
			i--;
		}
		return i < 0 || newline || ".!?:;-*•".indexOf(text.charAt(i)) >= 0;
	}

	private static String nz(String s) {
		return s == null ? "" : s;
	}

}
