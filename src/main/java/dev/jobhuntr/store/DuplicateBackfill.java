package dev.jobhuntr.store;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Keys and links postings stored before duplicate matching existed (duplicate-postings change, design
 * D5). It handles only postings without a match key, so after the first startup it finds nothing to do.
 * In each group of same-key postings the job is one already triaged (status other than NEW, the most
 * recent change winning), otherwise the earliest first seen; a job that already has the key is kept.
 */
@Component
public class DuplicateBackfill {

	private static final Logger log = LoggerFactory.getLogger(DuplicateBackfill.class);

	private final JdbcClient jdbc;

	private final TransactionTemplate tx;

	public DuplicateBackfill(JdbcClient jdbc, TransactionTemplate tx) {
		this.jdbc = jdbc;
		this.tx = tx;
	}

	@EventListener(ApplicationReadyEvent.class)
	void onStartup() {
		Result r = tx.execute(s -> run());
		if (r != null && r.keyed() > 0) {
			log.info("Matched {} stored postings: {} linked as copies of another job", r.keyed(), r.copies());
		}
	}

	/** Postings keyed and postings linked as copies. */
	public record Result(int keyed, int copies) {
	}

	private record Row(String id, String key, boolean triaged, Timestamp lastChange, Timestamp firstSeen) {
	}

	/** Runs in the caller's transaction. */
	public Result run() {
		jdbc.sql("select 1 from pg_advisory_xact_lock(:lock)").param("lock", PostingStore.LINK_LOCK).query(Integer.class).single();
		List<Row> rows = jdbc.sql("""
				select p.id, p.company, p.title, p.engagement, p.description, p.status, p.first_seen_at,
				  (select max(e.at) from job_status_event e where e.job_id = p.id) as last_change
				from job_posting p where p.match_key is null""")
			.query((rs, n) -> new Row(rs.getString("id"),
					PostingStore.keyOf(rs.getString("id"), rs.getString("company"), rs.getString("title"),
							rs.getString("engagement"), rs.getString("description")),
					!"NEW".equals(rs.getString("status")), rs.getTimestamp("last_change"), rs.getTimestamp("first_seen_at")))
			.list();
		Map<String, List<Row>> groups = new LinkedHashMap<>();
		rows.forEach(r -> groups.computeIfAbsent(r.key(), k -> new ArrayList<>()).add(r));
		int copies = 0;
		for (var group : groups.entrySet()) {
			String key = group.getKey();
			String job = jdbc.sql("""
					select id from job_posting where match_key = :key and duplicate_of is null
					order by first_seen_at, id limit 1""")
				.param("key", key)
				.query(String.class)
				.optional()
				.orElseGet(() -> pick(group.getValue()).id());
			for (Row r : group.getValue()) {
				boolean copy = !r.id().equals(job);
				jdbc.sql("update job_posting set match_key = :key, duplicate_of = :job where id = :id")
					.param("key", key)
					.param("job", copy ? job : null)
					.param("id", r.id())
					.update();
				if (copy) {
					copies++;
				}
			}
		}
		return new Result(rows.size(), copies);
	}

	/** The group's job: triaged (latest change first), then earliest first seen, then id. */
	static Row pick(List<Row> group) {
		return group.stream()
			.min(Comparator.comparing((Row r) -> !r.triaged())
				.thenComparing(r -> r.triaged() ? r.lastChange() : null, Comparator.nullsLast(Comparator.reverseOrder()))
				.thenComparing(Row::firstSeen)
				.thenComparing(Row::id))
			.orElseThrow();
	}

}
