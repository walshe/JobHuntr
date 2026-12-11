package dev.jobhuntr.store;

import java.security.SecureRandom;
import java.util.regex.Pattern;

/**
 * Posting ids: {@code jp_} plus six lowercase alphanumerics (design D6). Short and visibly typed so
 * agents can spot and correct ids. 36^6 ≈ 2.2 billion values; callers retry on the rare primary-key
 * collision. Run ids ({@code run_<n>}) come from the {@code ingestion_run_seq} sequence in the
 * database.
 */
public final class JobIds {

	public static final Pattern PATTERN = Pattern.compile("^jp_[a-z0-9]{6}$");

	private static final char[] ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789".toCharArray();

	private static final SecureRandom RANDOM = new SecureRandom();

	private JobIds() {
	}

	public static String next() {
		char[] c = new char[6];
		for (int i = 0; i < c.length; i++) {
			c[i] = ALPHABET[RANDOM.nextInt(ALPHABET.length)];
		}
		return "jp_" + new String(c);
	}

	public static boolean isValid(String id) {
		return id != null && PATTERN.matcher(id).matches();
	}

}
