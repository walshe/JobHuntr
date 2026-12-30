package dev.jobhuntr.store;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

import dev.jobhuntr.embedding.LocalEmbedder;
import dev.jobhuntr.extraction.ExtractionService;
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
	 * last_seen_at current), so re-extraction never makes an old listing look fresh. A posting date
	 * only moves forward: the stored document can be older than the last date seen. A jp_ id collision
	 * throws DuplicateKeyException: the caller retries in a new transaction.
	 */
	public boolean upsert(long rawDocumentId, String source, String sourceRef, String url, NormalisedPosting p,
			float[] embedding, String extractorVersion, Instant firstSeen, Instant lastSeen) {
		lock(); // before any row, as status changes do: the other order can deadlock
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
				  description = excluded.description,
				  posted_at = greatest(job_posting.posted_at, excluded.posted_at),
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
	 * Links a just-written posting (design D3). A changed key moves it: its new group and the group it left
	 * are both regrouped, so its former copies are re-homed by their own key and links stay one level
	 * deep. A posting is parted from its group with only the decisions made on it (design D4a): a copy
	 * that leaves, and the copies a job leaves behind, drop the status they had from the group. Closed
	 * listings go along with their job, since they hold its history and pack.
	 */
	void link(String id, String key) {
		lock();
		Optional<Link> found = jdbc.sql("select match_key, duplicate_of from job_posting where id = :id")
			.param("id", id)
			.query((rs, n) -> new Link(rs.getString(1), rs.getString(2)))
			.optional();
		String current = found.map(Link::key).orElse(null);
		if (key.equals(current)) {
			// Only a closed listing that is a job again can change the group now.
			if (jobIsClosed(id)) {
				regroup(key);
			}
			return;
		}
		if (current != null) {
			if (found.get().job() == null) {
				jdbc.sql("update job_posting p set match_key = :key where duplicate_of = :id and " + CLOSED)
					.param("key", key)
					.param("id", id)
					.param("closed", ExtractionService.NOT_A_JOB_WARNING)
					.update();
				jdbc.sql(OWN_STATUS + " and p.duplicate_of = :id and p.match_key = :old")
					.param("id", id)
					.param("old", current)
					.update();
			}
			else {
				jdbc.sql(OWN_STATUS + " and p.id = :id").param("id", id).update();
				if (madeTheLatestDecision(id, current)) {
					// Its decision leaves with it, so the others must not keep a status from it.
					jdbc.sql(OWN_STATUS + " and p.match_key = :old and p.id <> :id")
						.param("old", current)
						.param("id", id)
						.update();
				}
			}
		}
		jdbc.sql("update job_posting set match_key = :key where id = :id").param("key", key).param("id", id).update();
		regroup(key);
		if (current != null) {
			regroup(current);
		}
	}

	private record Link(String key, String job) {
	}

	/** Whether posting {@code p}'s source stopped describing a job (parameter {@code closed}: the warning). */
	static final String CLOSED = "cast(:closed as text) = any(p.extraction_warnings)";

	/**
	 * Gives postings the status last set on them, NEW if none. A NEW one keeps it: its job was reset by the
	 * user after any older decision.
	 */
	private static final String OWN_STATUS = """
			update job_posting p
			set status = coalesce((select e.status from job_status_event e where e.job_id = p.id
			                       order by e.at desc, e.id desc limit 1), 'NEW')
			where p.status <> 'NEW'""";

	/** Whether the group's latest status change is on this posting: a copy only if its listing had closed. */
	private boolean madeTheLatestDecision(String id, String key) {
		return jdbc.sql("""
				select coalesce((select e.job_id = :id from job_status_event e
				  join job_posting p on p.id = e.job_id
				  where p.match_key = :key order by e.at desc, e.id desc limit 1), false)""")
			.param("id", id)
			.param("key", key)
			.query(Boolean.class)
			.single();
	}

	private boolean jobIsClosed(String id) {
		return jdbc.sql("""
				select exists (select 1 from job_posting p
				  where p.id = (select coalesce(duplicate_of, id) from job_posting where id = :id)
				    and\s""" + CLOSED + ")")
			.param("id", id)
			.param("closed", ExtractionService.NOT_A_JOB_WARNING)
			.query(Boolean.class)
			.single();
	}

	/**
	 * Regroups after a posting was flagged as no longer describing a job. It stays in its group, so the job
	 * keeps its status, history and pack, but a live posting (if any) becomes the job.
	 */
	public void relinkClosed(long rawDocumentId) {
		lock();
		jdbc.sql("select match_key from job_posting where raw_document_id = :raw and match_key is not null")
			.param("raw", rawDocumentId)
			.query(String.class)
			.optional()
			.ifPresent(this::regroup);
	}

	/** Takes the linking lock for the rest of the transaction. */
	public void lock() {
		jdbc.sql("select 1 from pg_advisory_xact_lock(:lock)").param("lock", LINK_LOCK).query(Integer.class).single();
	}

	/**
	 * Makes one posting with this key the job and the others its copies, which take the job's status;
	 * returns the number of copies. The status is the triaged one (other than NEW, the most recent change
	 * winning), and its posting is the job, so linking never hides a shortlisted or dismissed job behind a
	 * NEW one; otherwise the current job stays the job, and failing that the earliest first seen. A closed
	 * listing (source no longer a job) is never the job while the group has a live one, but its status
	 * still counts. Copies always carry their job's status (see {@link JobStatusService}), so an old
	 * status of a copy never takes over.
	 */
	int regroup(String key) {
		return jdbc.sql("""
				with decided as (
				  select p.id, p.status from job_posting p
				  where p.match_key = :key
				  order by (p.status = 'NEW'),
				    case when p.status <> 'NEW'
				      then (select max(e.at) from job_status_event e where e.job_id = p.id) end desc nulls last,
				    (p.duplicate_of is not null), p.first_seen_at, p.id
				  limit 1),
				job as (
				  select p.id from job_posting p
				  where p.match_key = :key
				  order by (%s), (p.status = 'NEW'), (p.status <> 'NEW' and p.id <> (select id from decided)),
				    (p.duplicate_of is not null), p.first_seen_at, p.id
				  limit 1)
				update job_posting p
				set duplicate_of = nullif((select id from job), p.id),
				    status = (select status from decided)
				where p.match_key = :key
				returning p.duplicate_of""".formatted(CLOSED))
			.param("key", key)
			.param("closed", ExtractionService.NOT_A_JOB_WARNING)
			.query((rs, n) -> rs.getString(1))
			.list()
			.stream()
			.filter(Objects::nonNull)
			.mapToInt(x -> 1)
			.sum();
	}
}
