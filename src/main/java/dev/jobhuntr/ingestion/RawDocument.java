package dev.jobhuntr.ingestion;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;

/**
 * A fetched document stored unchanged (bronze, design D2). {@code contentHash} decides whether a
 * refetch counts as a change: by default it hashes the body, but a connector can hash a narrower
 * input (RSS hashes only title, link and description, design D3a).
 */
public record RawDocument(String source, String sourceRef, String url, Instant fetchedAt, String contentType,
		String body, String contentHash) {

	public static RawDocument of(String source, String sourceRef, String url, Instant fetchedAt, String contentType,
			String body) {
		return new RawDocument(source, sourceRef, url, fetchedAt, contentType, body, sha256(body));
	}

	public static String sha256(String text) {
		try {
			byte[] d = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(d);
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

}
