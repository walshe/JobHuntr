package dev.jobhuntr.ingestion;

/**
 * A pointer to one listing found by {@link SourceConnector#discover}. Our sources return the content
 * during discovery (API JSON, HN comment, RSS item), so the body travels with the ref and
 * {@link SourceConnector#fetch} just packages it. A scraping connector could leave body null and do
 * real work in fetch. A ref without a body but with a hashInput (getwork) is fetched only when that
 * hash differs from the stored one.
 *
 * @param hashInput what the content hash covers; null means the whole body
 */
public record ListingRef(String sourceRef, String url, String contentType, String body, String hashInput) {
}
