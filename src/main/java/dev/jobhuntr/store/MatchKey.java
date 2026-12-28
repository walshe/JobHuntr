package dev.jobhuntr.store;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The key that says two postings are the same job (duplicate-postings change, design D2).
 *
 * <p>
 * With a company: {@code c:<company>|<title>|<engagement>}. Without one, the title alone cannot tell
 * different jobs apart, so the description must match too: {@code d:<title>|<engagement>|<hash>}.
 * Normalising ignores case, punctuation, a leading source category tag such as "(IT)" (from a fixed
 * list, so "(Senior)" stays) and gender markers such as "(m/w/d)". Other bracketed text, such as
 * "(.NET/Azure)", is part of the title and kept, and symbols that tell technologies apart ("#" and "+",
 * as in C#, C++) are kept as words. A placeholder company ("unknown", "Confidential …", "Stealth …")
 * counts as no company, and a posting with neither a company nor a description never matches, since its
 * title alone cannot tell jobs apart.
 */
public final class MatchKey {

	/**
	 * A leading source category tag, as JobServe puts in front of titles: "(IT)", "(Engineering)". Only
	 * these words, so a title starting "(Senior)" or "(Lead)" keeps them.
	 */
	private static final Pattern CATEGORY = Pattern.compile("(?i)^\\s*\\((?:it|engineering|science|logistics|finance|"
			+ "construction|media|banking|telecoms?|telecommunications|energy|healthcare|sales|marketing|legal|"
			+ "education|admin|accountancy|insurance|retail|hospitality|manufacturing|technical)\\)\\s*");

	/** Company names that stand for "not disclosed": treated as no company. */
	private static final Pattern PLACEHOLDER_COMPANY = Pattern
		.compile("^(?:na|none|tbc|tba|hidden|private|client|clients|privateclient|various|company|employer|"
				+ "recruitmentagency|(?:unknown|undisclosed|notdisclosed|notstated|notspecified|notprovided|"
				+ "confidential|stealth|anonymous|unnamed|privatelyheld|ourclient|aclient|multiple|aleading).*)$");

	/**
	 * A candidate gender marker: two to four single letters separated by slashes. Only the forms in
	 * {@link #isGenderMarker} are removed, so "(H/W)" (hardware) stays.
	 */
	private static final Pattern GENDER = Pattern
		.compile("(?i)[(\\[]\\s*([a-z](?:\\s*/\\s*[a-z]){1,3})\\s*[)\\]]");

	/** Gender markers written as words: "(m/w/div)", "(gn)", "(all genders)", "[divers]". */
	private static final Pattern GENDER_WORDS = Pattern
		.compile("(?i)[(\\[]\\s*(?:all\\s+genders|gn|divers|m\\s*/\\s*w\\s*/\\s*div(?:ers)?)\\s*[)\\]]");

	/** Combining marks are kept, so vowel signs in Indic or Thai titles still tell words apart. */
	private static final Pattern NOT_LETTER_OR_DIGIT = Pattern.compile("[^\\p{L}\\p{M}\\p{N}]+");

	private MatchKey() {
	}

	/**
	 * The posting's key, or null when it has no usable title (such a posting never matches another).
	 */
	public static String of(String company, String title, String engagement, String description) {
		String t = title(title);
		if (t.isEmpty()) {
			return null;
		}
		String e = engagement == null ? "" : engagement.toUpperCase(Locale.ROOT);
		String c = company(company);
		if (!c.isEmpty()) {
			return "c:" + c + "|" + t + "|" + e;
		}
		if (description == null || description.isBlank()) {
			return null;
		}
		return "d:" + t + "|" + e + "|" + hash(description);
	}

	/** The company in plain form, or empty when it is missing or a placeholder. */
	static String company(String company) {
		String c = plain(company);
		return PLACEHOLDER_COMPANY.matcher(c).matches() ? "" : c;
	}

	/** The title without its category tag and gender markers, in plain lower-case letters and digits. */
	static String title(String title) {
		if (title == null) {
			return "";
		}
		String t = CATEGORY.matcher(title).replaceFirst("");
		t = GENDER_WORDS.matcher(t).replaceAll(" ");
		t = GENDER.matcher(t).replaceAll(m -> isGenderMarker(m.group(1)) ? " " : Matcher.quoteReplacement(m.group()));
		return plain(t);
	}

	/**
	 * Whether slash-separated letters are a gender marker: "m/f", "m/w", "h/f", "m/v", "h/m" and their
	 * reversals, or three or four different letters with a third option ("d" or "x") and at least one of
	 * m, w, f, v ("v" being Dutch "vrouw").
	 */
	static boolean isGenderMarker(String letters) {
		String s = letters.toLowerCase(Locale.ROOT).replaceAll("[\\s/]", "");
		if (s.chars().distinct().count() != s.length()) {
			return false;
		}
		if (s.length() == 2) {
			return Set.of("mf", "fm", "mw", "wm", "hf", "fh", "mv", "vm", "hm", "mh").contains(s);
		}
		return s.matches("[mwfdxhv]+") && (s.contains("d") || s.contains("x")) && s.matches(".*[mwfv].*");
	}

	/**
	 * Unicode-normalised (NFKC, so composed and decomposed accents agree), lower case, letters and digits
	 * only; "#" and "+" become words, so C#, C++ and C stay apart. Word gaps are removed too, so "Back-End"
	 * and "Backend" agree.
	 */
	static String plain(String s) {
		if (s == null) {
			return "";
		}
		String t = Normalizer.normalize(s, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
		t = t.replace("#", " sharp ").replace("+", " plus ");
		return NOT_LETTER_OR_DIGIT.matcher(t).replaceAll("");
	}

	/**
	 * A short hash of the description, normalised like {@link #plain} except that words stay apart: case,
	 * punctuation, accents written either way and any kind of space are ignored.
	 */
	static String hash(String description) {
		String d = description == null ? ""
				: NOT_LETTER_OR_DIGIT.matcher(Normalizer.normalize(description, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT))
					.replaceAll(" ")
					.strip();
		try {
			byte[] h = MessageDigest.getInstance("SHA-256").digest(d.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(h, 0, 8);
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

}
