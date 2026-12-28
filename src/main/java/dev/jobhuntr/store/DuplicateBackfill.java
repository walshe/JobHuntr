package dev.jobhuntr.store;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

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
 * upgrade, so the job is the triaged one, otherwise the earliest first seen.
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

}
