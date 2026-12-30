package dev.jobhuntr.ingestion;

import java.time.Instant;

/**
 * A pointer to one listing found by {@link SourceConnector#discover}. Our sources return the content
 * during discovery (API JSON, HN comment, RSS item), so the body travels with the ref and
 * {@link SourceConnector#fetch} just packages it. A scraping connector could leave body null and do
 * real work in fetch. A ref without a body but with a hashInput (getwork) is fetched only when that
 * hash differs from the stored one.
 *
 * @param hashInput what the content hash covers; null means the whole body
 * @param postedAt the posting date given with a ref that has no body; null when unknown
 */
public record ListingRef(String sourceRef, String url, String contentType, String body, String hashInput,
		Instant postedAt) {

	public ListingRef(String sourceRef, String url, String contentType, String body, String hashInput) {
		this(sourceRef, url, contentType, body, hashInput, null);
	}

}
