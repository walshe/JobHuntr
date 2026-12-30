package dev.jobhuntr.store;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.jobhuntr.domain.WorkMode;
import dev.jobhuntr.embedding.LocalEmbedder;
import dev.jobhuntr.extraction.ExtractionService;
import dev.jobhuntr.normalise.Regions;
import dev.jobhuntr.store.JobQuery.Sort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Filtered and semantic posting search (job-store spec, design D8). Builds one SQL statement from the
 * resolved filters; semantic queries are embedded with the same local model as the postings (D5) and
 * ranked by cosine distance. Pages use keyset cursors, so repeating a query with its cursor never
 * returns a row from an earlier page.
 *
 * <p>
 * Postings whose source document turned out not to be a job ({@link ExtractionService#NOT_A_JOB_WARNING})
 * are never returned, nor are copies of another job (duplicate-postings change, design D4): each job
 * comes once, with the number of its listings that still describe a job.
 */
@Repository
public class JobSearch {

	/** Ranks postings with no embedding after every embedded one (cosine distance is at most 2). */
	private static final double NO_EMBEDDING_DISTANCE = 2.0;

	private static final String COLUMNS = """
			id, title, company, engagement, rate_text, usd_day_est, rate_confidence, work_mode, remote_scope,
			allowed_regions, tz_overlap, skills, summary, first_seen_at, status,
			1 + (select count(*) from job_posting c where c.duplicate_of = job_posting.id
			  and not (cast(:notAJob as text) = any(c.extraction_warnings))) as listings""";

	private final JdbcClient jdbc;

	private final LocalEmbedder embedder;

	private final Regions regions;

	public JobSearch(JdbcClient jdbc, LocalEmbedder embedder, Regions regions) {
		this.jdbc = jdbc;
		this.embedder = embedder;
		this.regions = regions;
	}

	public JobPage search(JobQuery q) {
		Map<String, Object> params = new HashMap<>();
		String where = filters(q, params);
		Sort sort = q.effectiveSort();

		// Exact (sequential) distance on purpose: ordering by the coalesce expression keeps the planner off
		// the HNSW index, whose approximate scan can drop rows that the filters would keep. Exact search
		// over a single user's postings is a few milliseconds.
		String distance = "null::float8";
		if (q.text() != null) {
			params.put("qvec", LocalEmbedder.toPgVector(embedder.embed(q.text())));
			distance = "coalesce(embedding <=> cast(:qvec as vector), " + NO_EMBEDDING_DISTANCE + ")";
		}

		StringBuilder sql = new StringBuilder("select * from (select ").append(COLUMNS)
			.append(", ")
			.append(distance)
			.append(" as distance from job_posting where ")
			.append(where)
			.append(") p");
		if (q.cursor() != null) {
			sql.append(" where ").append(after(Cursor.decode(q.cursor(), q), sort, params));
		}
		sql.append(" order by ").append(switch (sort) {
			case NEWEST -> "first_seen_at desc, id desc";
			case RATE -> "usd_day_est desc nulls last, id desc";
			case RELEVANCE -> "distance asc, id asc";
		});
		sql.append(" limit :limit");
		params.put("limit", q.limit() + 1);

		List<JobRow> rows = new ArrayList<>(jdbc.sql(sql.toString()).params(params).query(JobSearch::row).list());
		String next = null;
		if (rows.size() > q.limit()) {
			rows.subList(q.limit(), rows.size()).clear();
			JobRow last = rows.getLast();
			next = new Cursor(Cursor.checkOf(q), keyOf(last, sort), last.id()).encode();
		}
		long total = jdbc.sql("select count(*) from job_posting where " + where)
			.params(params)
			.query(Long.class)
			.single();
		return new JobPage(List.copyOf(rows), next, total);
	}

	private String filters(JobQuery q, Map<String, Object> params) {
		List<String> and = new ArrayList<>();
		and.add("duplicate_of is null");
		and.add("not (cast(:notAJob as text) = any(extraction_warnings))");
		params.put("notAJob", ExtractionService.NOT_A_JOB_WARNING);

		if (!q.skills().isEmpty()) {
			and.add("skills && cast(:skills as text[])");
			params.put("skills", q.skills().toArray(String[]::new));
		}
		if (!q.engagements().isEmpty()) {
			and.add("engagement = any(cast(:engagements as text[]))");
			params.put("engagements", names(q.engagements()));
		}
		if (!q.workModes().isEmpty()) {
			List<String> modes = new ArrayList<>(List.of(names(q.workModes())));
			if (q.includeUnclear() && !modes.contains(WorkMode.UNKNOWN.name())) {
				modes.add(WorkMode.UNKNOWN.name());
			}
			and.add("work_mode = any(cast(:workModes as text[]))");
			params.put("workModes", modes.toArray(String[]::new));
		}
		if (!q.eligibleFor().isEmpty()) {
			String eligible = "remote_scope in ('WORLDWIDE', 'TIMEZONE_RESTRICTED')"
					+ " or (remote_scope = 'REGION_RESTRICTED' and allowed_regions && cast(:covering as text[]))";
			if (q.includeUnclear()) {
				eligible += " or remote_scope = 'UNCLEAR'";
			}
			and.add("(" + eligible + ")");
			params.put("covering", q.eligibleFor()
				.stream()
				.flatMap(c -> regions.covering(c.strip().toUpperCase(Locale.ROOT)).stream())
				.distinct()
				.toArray(String[]::new));
		}
		else if (!q.includeUnclear()) {
			and.add("remote_scope <> 'UNCLEAR'");
		}
		if (q.minRateUsdDay() != null) {
			// "Unrated" means no USD/day estimate: rate_confidence NONE, or a rate in a currency the FX
			// table doesn't know, which can't be compared either.
			and.add(q.includeUnrated() ? "(usd_day_est >= :minRate or usd_day_est is null)"
					: "usd_day_est >= :minRate");
			params.put("minRate", BigDecimal.valueOf(q.minRateUsdDay()));
		}
		if (!q.statuses().isEmpty()) {
			and.add("status = any(cast(:statuses as text[]))");
			params.put("statuses", names(q.statuses()));
		}
		if (q.firstSeenAfter() != null) {
			and.add("first_seen_at > :firstSeenAfter");
			params.put("firstSeenAfter", Timestamp.from(q.firstSeenAfter()));
		}
		if (q.postedSince() != null) {
			// Only unreviewed jobs age out: an old job the user applied to must stay findable. A listing with
			// no posted date counts from when it was first stored (max-posting-age change, design D2, D3).
			and.add("""
					(status <> 'NEW' or coalesce(posted_at, first_seen_at) >= :postedSince
					  or exists (select 1 from job_posting c where c.duplicate_of = job_posting.id
					    and not (cast(:notAJob as text) = any(c.extraction_warnings))
					    and coalesce(c.posted_at, c.first_seen_at) >= :postedSince))""");
			params.put("postedSince", Timestamp.from(q.postedSince()));
		}
		return String.join(" and ", and);
	}

	/** Rows strictly after the cursor's row in the page order. */
	private static String after(Cursor c, Sort sort, Map<String, Object> params) {
		params.put("cursorId", c.id());
		try {
			switch (sort) {
				case NEWEST -> {
					params.put("cursorKey", Timestamp.from(Instant.parse(c.key())));
					return "(first_seen_at, id) < (:cursorKey, :cursorId)";
				}
				case RATE -> {
					if (Cursor.NONE.equals(c.key())) {
						return "(usd_day_est is null and id < :cursorId)";
					}
					params.put("cursorKey", new BigDecimal(c.key()));
					return "(usd_day_est < :cursorKey or (usd_day_est = :cursorKey and id < :cursorId)"
							+ " or usd_day_est is null)";
				}
				case RELEVANCE -> {
					params.put("cursorKey", Double.parseDouble(c.key()));
					return "(distance > :cursorKey or (distance = :cursorKey and id > :cursorId))";
				}
				default -> throw new IllegalStateException(sort.name());
			}
		}
		catch (RuntimeException e) {
			throw new IllegalArgumentException(
					"cursor is not valid; pass next_cursor exactly as returned, or omit it for the first page");
		}
	}

	private static String keyOf(JobRow r, Sort sort) {
		return switch (sort) {
			case NEWEST -> r.firstSeenAt().toString();
			case RATE -> r.usdDayEst() == null ? Cursor.NONE : r.usdDayEst().toPlainString();
			case RELEVANCE -> Double.toString(r.distance());
		};
	}

	private static String[] names(List<? extends Enum<?>> values) {
		return values.stream().map(Enum::name).toArray(String[]::new);
	}

	private static JobRow row(ResultSet rs, int n) throws SQLException {
		double d = rs.getDouble("distance");
		Double distance = rs.wasNull() ? null : d;
		return new JobRow(rs.getString("id"), rs.getString("title"), rs.getString("company"),
				rs.getString("engagement"), rs.getString("rate_text"), rs.getBigDecimal("usd_day_est"),
				rs.getString("rate_confidence"), rs.getString("work_mode"), rs.getString("remote_scope"),
				strings(rs.getArray("allowed_regions")), rs.getString("tz_overlap"), strings(rs.getArray("skills")),
				rs.getString("summary"), rs.getTimestamp("first_seen_at").toInstant(), rs.getString("status"),
				distance, rs.getInt("listings"));
	}

	private static List<String> strings(Array a) throws SQLException {
		return a == null ? List.of() : List.of((String[]) a.getArray());
	}

}
