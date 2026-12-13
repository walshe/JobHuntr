package dev.jobhuntr.store;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HexFormat;
import java.util.zip.CRC32;

/**
 * Keyset cursor: the sort key and id of the last row on a page, plus a check value of the query it
 * belongs to. Opaque to callers (base64url). Keyset rather than offset, so postings ingested between
 * pages never shift or repeat rows.
 *
 * @param key the last row's sort key as text: first_seen_at instant (NEWEST), usd_day_est or "-" for
 * none (RATE), cosine distance (RELEVANCE)
 */
record Cursor(String query, String key, String id) {

	static final String NONE = "-";

	static String checkOf(JobQuery q) {
		CRC32 crc = new CRC32();
		crc.update(q.fingerprint().getBytes(StandardCharsets.UTF_8));
		return HexFormat.of().toHexDigits((int) crc.getValue());
	}

	String encode() {
		return Base64.getUrlEncoder()
			.withoutPadding()
			.encodeToString((query + "|" + key + "|" + id).getBytes(StandardCharsets.UTF_8));
	}

	/** Decodes a cursor and checks it came from the same query. */
	static Cursor decode(String cursor, JobQuery q) {
		String[] parts;
		try {
			parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|", -1);
		}
		catch (IllegalArgumentException e) {
			parts = new String[0];
		}
		if (parts.length != 3 || !JobIds.isValid(parts[2])) {
			throw new IllegalArgumentException(
					"cursor is not valid; pass next_cursor exactly as returned, or omit it for the first page");
		}
		if (!parts[0].equals(checkOf(q))) {
			throw new IllegalArgumentException("cursor belongs to a different query; repeat the original "
					+ "filters and sort with it, or omit it to start again");
		}
		return new Cursor(parts[0], parts[1], parts[2]);
	}

}
