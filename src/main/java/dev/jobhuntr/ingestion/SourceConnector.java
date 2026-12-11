package dev.jobhuntr.ingestion;

import java.time.Instant;

/**
 * Knows how to get listings from one source (design D3). Connectors know nothing about storage or
 * extraction: the ingestion run loops discover, then fetch, then store.
 */
public interface SourceConnector {

	/** Source id as stored on documents and accepted by refresh_sources, e.g. "remotive", "jobserve". */
	String id();

	/**
	 * Finds current listings. {@code since} is the last successful run of this source (null on first
	 * run); connectors may use it to limit work but are not required to: unchanged documents are skipped
	 * by content hash anyway.
	 */
	Discovery discover(Instant since);

	/** Turns a ref into a raw document. The default packages a ref whose body came with discovery. */
	default RawDocument fetch(ListingRef ref, Instant now) {
		if (ref.body() == null) {
			throw new IllegalStateException(id() + " returned a ref without a body and does not implement fetch");
		}
		String hash = RawDocument.sha256(ref.hashInput() != null ? ref.hashInput() : ref.body());
		return new RawDocument(id(), ref.sourceRef(), ref.url(), now, ref.contentType(), ref.body(), hash);
	}

}
