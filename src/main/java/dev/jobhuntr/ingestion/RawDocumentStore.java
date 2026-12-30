package dev.jobhuntr.ingestion;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stores raw documents with content-hash change detection (source-ingestion spec, design D2):
 * same hash means only last-seen times and a newer posting date move, and nothing is queued; a
 * different hash replaces the body and queues re-extraction.
 */
@Repository
public class RawDocumentStore {

	public enum Result {

		NEW, CHANGED, UNCHANGED

	}

	private final JdbcClient jdbc;

	public RawDocumentStore(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	@Transactional
	public Result save(RawDocument doc, Instant now) {
		Timestamp seen = Timestamp.from(now);
		Optional<Existing> existing = jdbc
			.sql("select id, content_hash from raw_document where source = :s and source_ref = :r for update")
			.param("s", doc.source())
			.param("r", doc.sourceRef())
			.query((rs, i) -> new Existing(rs.getLong(1), rs.getString(2)))
			.optional();
		if (existing.isEmpty()) {
			jdbc.sql("""
					insert into raw_document (source, source_ref, url, fetched_at, last_seen_at, content_type, body, content_hash)
					values (:s, :r, :url, :fetched, :seen, :ct, :body, :hash)""")
				.param("s", doc.source())
				.param("r", doc.sourceRef())
				.param("url", doc.url())
				.param("fetched", Timestamp.from(doc.fetchedAt()))
				.param("seen", seen)
				.param("ct", doc.contentType())
				.param("body", doc.body())
				.param("hash", doc.contentHash())
				.update();
			return Result.NEW;
		}
		long id = existing.get().id();
		touchPosting(id, seen, PostedDate.of(doc));
		if (existing.get().hash().equals(doc.contentHash())) {
			jdbc.sql("update raw_document set last_seen_at = :seen where id = :id").param("seen", seen).param("id", id).update();
			return Result.UNCHANGED;
		}
		jdbc.sql("""
				update raw_document
				   set url = :url, fetched_at = :fetched, last_seen_at = :seen, content_type = :ct, body = :body,
				       content_hash = :hash, extraction_state = 'PENDING', error = null
				 where id = :id""")
			.param("url", doc.url())
			.param("fetched", Timestamp.from(doc.fetchedAt()))
			.param("seen", seen)
			.param("ct", doc.contentType())
			.param("body", doc.body())
			.param("hash", doc.contentHash())
			.param("id", id)
			.update();
		return Result.CHANGED;
	}

	/**
	 * For a listing whose content hash is known before it is fetched: when it equals the stored one, moves
	 * the last-seen times, and the posting date when {@code postedAt} is newer, like an unchanged
	 * {@link #save} and returns true. False means fetch it.
	 */
	@Transactional
	public boolean seenUnchanged(String source, String sourceRef, String contentHash, Instant postedAt,
			Instant now) {
		Timestamp seen = Timestamp.from(now);
		Optional<Long> id = jdbc.sql("""
				update raw_document set last_seen_at = :seen
				 where source = :s and source_ref = :r and content_hash = :hash returning id""")
			.param("seen", seen)
			.param("s", source)
			.param("r", sourceRef)
			.param("hash", contentHash)
			.query(Long.class)
			.optional();
		id.ifPresent(i -> touchPosting(i, seen, postedAt));
		return id.isPresent();
	}

	/** greatest() ignores nulls, so a listing without a date keeps the one it has (max-posting-age, design D5). */
	private void touchPosting(long rawId, Timestamp seen, Instant postedAt) {
		jdbc.sql("""
				update job_posting set last_seen_at = :seen,
				       posted_at = greatest(posted_at, cast(:posted as timestamptz))
				 where raw_document_id = :id""")
			.param("posted", postedAt == null ? null : Timestamp.from(postedAt))
			.param("seen", seen)
			.param("id", rawId)
			.update();
	}

	private record Existing(long id, String hash) {
	}

}
