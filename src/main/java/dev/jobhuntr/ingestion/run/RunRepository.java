package dev.jobhuntr.ingestion.run;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Persistence for ingestion_run / ingestion_run_source. */
@Repository
public class RunRepository {

	private final JdbcClient jdbc;

	public RunRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public String create(Trigger trigger, Instant startedAt) {
		return jdbc.sql("insert into ingestion_run (trigger, started_at) values (:t, :at) returning id")
			.param("t", trigger.name())
			.param("at", Timestamp.from(startedAt))
			.query(String.class)
			.single();
	}

	public void saveSource(String runId, SourceSummary s) {
		jdbc.sql("""
				insert into ingestion_run_source (run_id, source, fetched, unchanged, extracted, new_jobs, failed, error)
				values (:run, :src, :f, :u, :x, :n, :fl, :e)
				on conflict (run_id, source) do update set fetched = excluded.fetched, unchanged = excluded.unchanged,
				  extracted = excluded.extracted, new_jobs = excluded.new_jobs, failed = excluded.failed, error = excluded.error""")
			.param("run", runId)
			.param("src", s.source())
			.param("f", s.fetched())
			.param("u", s.unchanged())
			.param("x", s.extracted())
			.param("n", s.newJobs())
			.param("fl", s.failed())
			.param("e", s.error())
			.update();
	}

	public void finish(String runId, RunStatus status, Instant finishedAt) {
		jdbc.sql("update ingestion_run set status = :s, finished_at = :at where id = :id")
			.param("s", status.name())
			.param("at", Timestamp.from(finishedAt))
			.param("id", runId)
			.update();
	}

	/**
	 * Runs left RUNNING by a crash or restart can never finish; mark them FAILED. Only runs started
	 * before {@code startedBefore} (this process's boot) are touched, so a run already started by this
	 * process is left alone.
	 */
	public int failInterrupted(Instant startedBefore, Instant now) {
		return jdbc
			.sql("update ingestion_run set status = 'FAILED', finished_at = :at where status = 'RUNNING' and started_at < :before")
			.param("at", Timestamp.from(now))
			.param("before", Timestamp.from(startedBefore))
			.update();
	}

	/** When this source last completed a run without error (for connectors' {@code since}). */
	public Optional<Instant> lastSuccess(String source) {
		return jdbc.sql("""
				select max(r.started_at) from ingestion_run r join ingestion_run_source s on s.run_id = r.id
				 where s.source = :src and (s.error is null or s.error like :notFetch) and r.status = 'DONE'""")
			.param("src", source)
			.param("notFetch", RunStep.NOT_A_FETCH_PROBLEM + "%")
			.query(Timestamp.class)
			.optional()
			.map(Timestamp::toInstant);
	}

	/** A source's row in its most recent run (sources://status). */
	public record LastRun(String runId, RunStatus runStatus, Instant startedAt, Instant finishedAt,
			SourceSummary counts) {
	}

	/** Each source's most recent run, keyed by source id. */
	public java.util.Map<String, LastRun> lastRunBySource() {
		java.util.Map<String, LastRun> out = new java.util.LinkedHashMap<>();
		jdbc.sql("""
				select distinct on (s.source) s.source, s.fetched, s.unchanged, s.extracted, s.new_jobs, s.failed,
				  s.error, r.id, r.status, r.started_at, r.finished_at
				from ingestion_run_source s join ingestion_run r on r.id = s.run_id
				order by s.source, r.seq desc""")
			.query((rs, i) -> new LastRun(rs.getString("id"), RunStatus.valueOf(rs.getString("status")),
					rs.getTimestamp("started_at").toInstant(),
					rs.getTimestamp("finished_at") == null ? null : rs.getTimestamp("finished_at").toInstant(),
					new SourceSummary(rs.getString("source"), rs.getInt("fetched"), rs.getInt("unchanged"),
							rs.getInt("extracted"), rs.getInt("new_jobs"), rs.getInt("failed"), rs.getString("error"))))
			.list()
			.forEach(l -> out.put(l.counts().source(), l));
		return out;
	}

	/** The run in progress, if any. */
	public Optional<String> running() {
		return jdbc.sql("select id from ingestion_run where status = 'RUNNING' order by seq desc limit 1")
			.query(String.class)
			.optional();
	}

	public Optional<RunSummary> find(String runId) {
		return jdbc.sql("select id, trigger, status, started_at, finished_at from ingestion_run where id = :id")
			.param("id", runId)
			.query((rs, i) -> new RunSummary(rs.getString("id"), Trigger.valueOf(rs.getString("trigger")),
					RunStatus.valueOf(rs.getString("status")), rs.getTimestamp("started_at").toInstant(),
					rs.getTimestamp("finished_at") == null ? null : rs.getTimestamp("finished_at").toInstant(),
					sources(runId)))
			.optional();
	}

	private List<SourceSummary> sources(String runId) {
		return jdbc.sql("""
				select source, fetched, unchanged, extracted, new_jobs, failed, error
				  from ingestion_run_source where run_id = :id order by source""")
			.param("id", runId)
			.query((rs, i) -> new SourceSummary(rs.getString(1), rs.getInt(2), rs.getInt(3), rs.getInt(4),
					rs.getInt(5), rs.getInt(6), rs.getString(7)))
			.list();
	}

}
