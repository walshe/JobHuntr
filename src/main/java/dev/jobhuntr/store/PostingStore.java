package dev.jobhuntr.store;

import java.sql.Timestamp;
import java.time.Instant;

import dev.jobhuntr.embedding.LocalEmbedder;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Writes postings. A posting belongs to one raw document; re-extraction updates the extracted fields
 * but keeps the posting's id, status, status history, notes and first_seen_at (posting-extraction
 * spec, "Extraction versioning"). Each write also links the posting to the job it is a copy of, if any
 * (duplicate-postings change, design D3).
 */
@Repository
public class PostingStore {

	/**
	 * Transaction-scoped advisory lock taken while linking, so two postings of one job written at the same
	 * time (or a write during the startup backfill) cannot both become the job.
	 */
	static final long LINK_LOCK = 0x6a6f62_6475706cL;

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
		Written written = jdbc.sql("""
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
				returning id, (xmax = 0) as inserted""")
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
			.query((rs, n) -> new Written(rs.getString("id"), rs.getBoolean("inserted")))
			.single();
		link(written.id(), keyOf(written.id(), p.company(), p.title(), p.engagement(), p.description()));
		return written.inserted();
	}

	private record Written(String id, boolean inserted) {
	}

	/**
	 * The stored match key: {@link MatchKey#of}, or, for a posting that must never match another, a key
	 * of its own.
	 */
	static String keyOf(String id, String company, String title, String engagement, String description) {
		String key = MatchKey.of(company, title, engagement, description);
		return key != null ? key : "none:" + id;
	}

	/**
	 * Links a just-written posting (design D3). Unchanged key: nothing to do. Otherwise the posting becomes
	 * a copy of the earliest-seen job with its key, taking its own copies along so links stay one level
	 * deep, or becomes a job when there is none.
	 */
	void link(String id, String key) {
		jdbc.sql("select 1 from pg_advisory_xact_lock(:lock)").param("lock", LINK_LOCK).query(Integer.class).single();
		String current = jdbc.sql("select match_key from job_posting where id = :id")
			.param("id", id)
			.query(String.class)
			.optional()
			.orElse(null);
		if (key.equals(current)) {
			return;
		}
		jdbc.sql("update job_posting set match_key = :key where id = :id").param("key", key).param("id", id).update();
		String job = jdbc.sql("""
				select id from job_posting
				where match_key = :key and duplicate_of is null and id <> :id
				order by first_seen_at, id limit 1""")
			.param("key", key)
			.param("id", id)
			.query(String.class)
			.optional()
			.orElse(null);
		if (job == null) {
			jdbc.sql("update job_posting set duplicate_of = null where id = :id").param("id", id).update();
		}
		else {
			jdbc.sql("update job_posting set duplicate_of = :job where id = :id or duplicate_of = :id")
				.param("job", job)
				.param("id", id)
				.update();
		}
	}

}
