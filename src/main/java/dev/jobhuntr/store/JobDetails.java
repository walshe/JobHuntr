package dev.jobhuntr.store;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import dev.jobhuntr.extraction.ExtractionService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Reads one job in full, with its status history and listings (get_job and the job:// resource). A copy's
 * id reads its job (duplicate-postings change, design D4).
 */
@Repository
public class JobDetails {

	public record Detail(String id, String source, String sourceRef, String url, String title, String company,
			String engagement, String workMode, String rateText, BigDecimal rateMin, BigDecimal rateMax,
			String currency, String ratePeriod, BigDecimal usdDayEst, String rateConfidence, String remoteScope,
			List<String> allowedRegions, String tzOverlap, List<String> skills, String summary, String description,
			Instant postedAt, Instant firstSeenAt, Instant lastSeenAt, String status, List<String> warnings,
			String extractorVersion, List<StatusEvent> history, List<Listing> listings) {
	}

	/** Where the job is listed: the job's own posting first, then its live copies by first seen. */
	public record Listing(String source, String url, Instant postedAt) {
	}

	public record StatusEvent(String status, String note, Instant at) {
	}

	private final JdbcClient jdbc;

	public JobDetails(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** The job a posting id stands for: its own id, or the job it is a copy of; empty when unknown. */
	public Optional<String> jobOf(String id) {
		if (id == null || !JobIds.isValid(id)) {
			return Optional.empty();
		}
		return jdbc.sql("select coalesce(duplicate_of, id) from job_posting where id = :id")
			.param("id", id)
			.query(String.class)
			.optional();
	}

	/** The ids of a job's postings: the job first, then its copies by first seen. */
	public List<String> postingsOf(String jobId) {
		return jdbc.sql("""
				select id from job_posting where id = :id or duplicate_of = :id
				order by (id <> :id), first_seen_at, id""")
			.param("id", jobId)
			.query(String.class)
			.list();
	}

	public Optional<Detail> find(String postingId) {
		Optional<String> job = jobOf(postingId);
		if (job.isEmpty()) {
			return Optional.empty();
		}
		String id = job.get();
		List<Listing> listings = jdbc.sql("""
				select source, url, posted_at from job_posting
				where id = :id or (duplicate_of = :id and not (cast(:notAJob as text) = any(extraction_warnings)))
				order by (id <> :id), first_seen_at, id""")
			.param("id", id)
			.param("notAJob", ExtractionService.NOT_A_JOB_WARNING)
			.query((rs, n) -> new Listing(rs.getString(1), rs.getString(2), instant(rs.getTimestamp(3))))
			.list();
		// Changes made on a posting before it became a copy are the job's history too.
		List<StatusEvent> history = jdbc.sql("""
				select status, note, at from job_status_event
				where job_id in (select id from job_posting where id = :id or duplicate_of = :id)
				order by at, id""")
			.param("id", id)
			.query((rs, n) -> new StatusEvent(rs.getString(1), rs.getString(2), rs.getTimestamp(3).toInstant()))
			.list();
		return jdbc.sql("""
				select id, source, source_ref, url, title, company, engagement, work_mode, rate_text, rate_min,
				  rate_max, currency, rate_period, usd_day_est, rate_confidence, remote_scope, allowed_regions,
				  tz_overlap, skills, summary, description, posted_at, first_seen_at, last_seen_at, status,
				  extraction_warnings, extractor_version
				from job_posting where id = :id""")
			.param("id", id)
			.query((rs, n) -> new Detail(rs.getString("id"), rs.getString("source"), rs.getString("source_ref"),
					rs.getString("url"), rs.getString("title"), rs.getString("company"), rs.getString("engagement"),
					rs.getString("work_mode"), rs.getString("rate_text"), rs.getBigDecimal("rate_min"),
					rs.getBigDecimal("rate_max"), rs.getString("currency"), rs.getString("rate_period"),
					rs.getBigDecimal("usd_day_est"), rs.getString("rate_confidence"), rs.getString("remote_scope"),
					strings(rs.getArray("allowed_regions")), rs.getString("tz_overlap"), strings(rs.getArray("skills")),
					rs.getString("summary"), rs.getString("description"), instant(rs.getTimestamp("posted_at")),
					instant(rs.getTimestamp("first_seen_at")), instant(rs.getTimestamp("last_seen_at")),
					rs.getString("status"), strings(rs.getArray("extraction_warnings")),
					rs.getString("extractor_version"), history, listings))
			.optional();
	}

	private static Instant instant(Timestamp t) {
		return t == null ? null : t.toInstant();
	}

	private static List<String> strings(Array a) throws SQLException {
		return a == null ? List.of() : List.of((String[]) a.getArray());
	}

}
