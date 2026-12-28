package dev.jobhuntr.store;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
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
		.compile("^(?:na|none|tbc|tba|hidden|private|client|ourclient|privateclient|"
				+ "(?:unknown|undisclosed|notdisclosed|notstated|notspecified|notprovided|confidential|stealth|"
				+ "anonymous|unnamed|privatelyheld).*)$");

	/**
	 * A candidate gender marker: two to four single letters separated by slashes. Only the forms in
	 * {@link #isGenderMarker} are removed, so "(H/W)" (hardware) stays.
	 */
	private static final Pattern GENDER = Pattern.compile("(?i)\\(\\s*([a-z](?:\\s*/\\s*[a-z]){1,3})\\s*\\)");

	private static final Pattern NOT_LETTER_OR_DIGIT = Pattern.compile("[^\\p{L}\\p{N}]+");

	private static final Pattern SPACE = Pattern.compile("\\s+");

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
		t = GENDER.matcher(t).replaceAll(m -> isGenderMarker(m.group(1)) ? " " : Matcher.quoteReplacement(m.group()));
		return plain(t);
	}

	/**
	 * Whether slash-separated letters are a gender marker: "m/f", "m/w", "h/f" and their reversals, or
	 * three or four letters with a third option ("d" or "x") and at least one of m, w, f, all different.
	 */
	static boolean isGenderMarker(String letters) {
		String s = letters.toLowerCase(Locale.ROOT).replaceAll("[\\s/]", "");
		if (s.chars().distinct().count() != s.length()) {
			return false;
		}
		if (s.length() == 2) {
			return Set.of("mf", "fm", "mw", "wm", "hf", "fh").contains(s);
		}
		return s.matches("[mwfdxh]+") && (s.contains("d") || s.contains("x")) && s.matches(".*[mwf].*");
	}

	/** Lower case, letters and digits only; "#" and "+" become words, so C#, C++ and C stay apart. */
	static String plain(String s) {
		if (s == null) {
			return "";
		}
		String t = s.toLowerCase(Locale.ROOT).replace("#", " sharp ").replace("+", " plus ");
		return NOT_LETTER_OR_DIGIT.matcher(t).replaceAll("");
	}

	/** A short hash of the description with case and whitespace ignored. */
	static String hash(String description) {
		String d = description == null ? "" : SPACE.matcher(description.toLowerCase(Locale.ROOT)).replaceAll(" ").strip();
		try {
			byte[] h = MessageDigest.getInstance("SHA-256").digest(d.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(h, 0, 8);
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

}
