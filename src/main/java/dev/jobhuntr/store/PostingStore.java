package dev.jobhuntr.store;

import java.sql.Timestamp;
import java.time.Instant;

import dev.jobhuntr.embedding.LocalEmbedder;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Writes postings. A posting belongs to one raw document; re-extraction updates the extracted fields
 * but keeps the posting's id, status, status history, notes and first_seen_at (posting-extraction
 * spec, "Extraction versioning").
 */
@Repository
public class PostingStore {

	private final JdbcClient jdbc;

	public PostingStore(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * Inserts or updates the posting for a raw document; returns true if it was new. A new posting takes
	 * first/last seen from its raw document's fetch history; an update leaves them alone (fetches keep
	 * last_seen_at current), so re-extraction never makes an old listing look fresh. A jp_ id collision
	 * throws DuplicateKeyException: the caller retries in a new transaction.
	 */
	public boolean upsert(long rawDocumentId, String source, String sourceRef, String url, NormalisedPosting p,
			float[] embedding, String extractorVersion, Instant firstSeen, Instant lastSeen) {
		return jdbc.sql("""
				insert into job_posting (id, raw_document_id, source, source_ref, url, title, company, engagement,
				  work_mode, rate_text, rate_min, rate_max, currency, rate_period, usd_day_est, rate_confidence,
				  remote_scope, allowed_regions, tz_overlap, skills, summary, description, posted_at,
				  first_seen_at, last_seen_at, extraction_warnings, extractor_version, embedding)
				values (:id, :raw, :source, :ref, :url, :title, :company, :engagement, :workMode, :rateText,
				  :rateMin, :rateMax, :currency, :ratePeriod, :usd, :rateConfidence, :remoteScope, :regions,
				  :tz, :skills, :summary, :description, :postedAt, :firstSeen, :lastSeen, :warnings, :version,
				  cast(:embedding as vector))
				on conflict (raw_document_id) do update set
				  url = excluded.url, title = excluded.title, company = excluded.company,
				  engagement = excluded.engagement, work_mode = excluded.work_mode,
				  rate_text = excluded.rate_text, rate_min = excluded.rate_min, rate_max = excluded.rate_max,
				  currency = excluded.currency, rate_period = excluded.rate_period,
				  usd_day_est = excluded.usd_day_est, rate_confidence = excluded.rate_confidence,
				  remote_scope = excluded.remote_scope, allowed_regions = excluded.allowed_regions,
				  tz_overlap = excluded.tz_overlap, skills = excluded.skills, summary = excluded.summary,
				  description = excluded.description, posted_at = excluded.posted_at,
				  extraction_warnings = excluded.extraction_warnings,
				  extractor_version = excluded.extractor_version, embedding = excluded.embedding
				returning (xmax = 0) as inserted""")
			.param("id", JobIds.next())
			.param("raw", rawDocumentId)
			.param("source", source)
			.param("ref", sourceRef)
			.param("url", url)
			.param("title", p.title())
			.param("company", p.company())
			.param("engagement", p.engagement())
			.param("workMode", p.workMode())
			.param("rateText", p.rateText())
			.param("rateMin", p.rateMin())
			.param("rateMax", p.rateMax())
			.param("currency", p.currency())
			.param("ratePeriod", p.ratePeriod())
			.param("usd", p.usdDayEst())
			.param("rateConfidence", p.rateConfidence())
			.param("remoteScope", p.remoteScope())
			.param("regions", p.allowedRegions().toArray(String[]::new))
			.param("tz", p.tzOverlap())
			.param("skills", p.skills().toArray(String[]::new))
			.param("summary", p.summary())
			.param("description", p.description())
			.param("postedAt", p.postedAt() == null ? null : Timestamp.from(p.postedAt()))
			.param("firstSeen", Timestamp.from(firstSeen))
			.param("lastSeen", Timestamp.from(lastSeen))
			.param("warnings", p.warnings().toArray(String[]::new))
			.param("version", extractorVersion)
			.param("embedding", LocalEmbedder.toPgVector(embedding))
			.query(Boolean.class)
			.single();
	}

}
