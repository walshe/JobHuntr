package dev.jobhuntr.ingestion;

import java.time.Instant;

/** A fetched document stored unchanged (bronze). Expanded in task 5.1. */
public record RawDocument(String source, String sourceRef, String url, Instant fetchedAt, String contentType,
		String body) {
}
