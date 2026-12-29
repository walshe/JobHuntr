package dev.jobhuntr.store;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import dev.jobhuntr.extraction.ExtractionService;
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
 * Each group touched is regrouped by {@link PostingStore#regroup}, including postings keyed since the
 * upgrade, so the job is the triaged one, otherwise the earliest first seen. Every startup also repairs
 * links made by an earlier version: copies without their job's status, and closed listings that hide
 * live ones.
 */
@Component
public class DuplicateBackfill {

	private static final Logger log = LoggerFactory.getLogger(DuplicateBackfill.class);

	private final JdbcClient jdbc;

	private final TransactionTemplate tx;

	private final PostingStore store;

	public DuplicateBackfill(JdbcClient jdbc, TransactionTemplate tx, PostingStore store) {
		this.jdbc = jdbc;
		this.tx = tx;
		this.store = store;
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

	private record Row(String id, String key) {
	}

	/** Runs in the caller's transaction. */
	public Result run() {
		store.lock();
		repair();
		List<Row> rows = jdbc.sql("""
				select id, company, title, engagement, description from job_posting where match_key is null""")
			.query((rs, n) -> new Row(rs.getString("id"), PostingStore.keyOf(rs.getString("id"), rs.getString("company"),
					rs.getString("title"), rs.getString("engagement"), rs.getString("description"))))
			.list();
		Set<String> keys = new LinkedHashSet<>();
		for (Row r : rows) {
			jdbc.sql("update job_posting set match_key = :key where id = :id").param("key", r.key()).param("id", r.id()).update();
			keys.add(r.key());
		}
		// Postings keyed earlier (written since the upgrade) are in these groups too, so a triaged older
		// posting still wins over a new one.
		int copies = keys.stream().mapToInt(store::regroup).sum();
		return new Result(rows.size(), copies);
	}

	/** Finds nothing to do once the links are right. The statuses come first: regrouping reads them. */
	private void repair() {
		// That version let a status be set on a copy, so the latest change on any posting is the job's.
		int statuses = jdbc.sql("""
				with mixed as (
				  select j.id, coalesce((select e.status from job_status_event e
				      where e.job_id in (select id from job_posting where id = j.id or duplicate_of = j.id)
				      order by e.at desc, e.id desc limit 1), j.status) as status
				  from job_posting j
				  where exists (select 1 from job_posting c where c.duplicate_of = j.id and c.status <> j.status))
				update job_posting p set status = m.status from mixed m
				where (p.id = m.id or p.duplicate_of = m.id) and p.status <> m.status""").update();
		List<String> hidden = jdbc.sql("""
				select distinct p.match_key from job_posting p join job_posting c on c.duplicate_of = p.id
				where p.match_key is not null and %s and not (cast(:closed as text) = any(c.extraction_warnings))"""
			.formatted(PostingStore.CLOSED))
			.param("closed", ExtractionService.NOT_A_JOB_WARNING)
			.query(String.class)
			.list();
		hidden.forEach(store::regroup);
		if (statuses > 0 || !hidden.isEmpty()) {
			log.info("Repaired duplicate links: {} postings took their job's status, {} jobs moved to a live listing",
					statuses, hidden.size());
		}
	}

}
