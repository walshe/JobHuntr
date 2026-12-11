package dev.jobhuntr.ingestion;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import dev.jobhuntr.TestcontainersConfiguration;
import dev.jobhuntr.store.JobIds;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;

/** "Raw document storage with change detection" scenarios. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(TestcontainersConfiguration.class)
class RawDocumentStoreTest {

	@Autowired
	RawDocumentStore store;

	@Autowired
	JdbcClient jdbc;

	final Instant t0 = Instant.parse("2026-12-01T00:00:00Z");

	@Test
	void newThenUnchangedThenChanged() {
		String ref = "store-" + System.nanoTime();
		assertThat(store.save(doc(ref, "v1"), t0)).isEqualTo(RawDocumentStore.Result.NEW);

		// Simulate extraction having happened, with a linked posting.
		long rawId = jdbc.sql("select id from raw_document where source_ref = :r").param("r", ref).query(Long.class).single();
		jdbc.sql("update raw_document set extraction_state = 'DONE' where id = :id").param("id", rawId).update();
		String jobId = JobIds.next();
		jdbc.sql("""
				insert into job_posting (id, raw_document_id, source, source_ref, title, engagement, work_mode,
				  rate_confidence, remote_scope, first_seen_at, last_seen_at, extractor_version)
				values (:id, :raw, 'test', :r, 't', 'CONTRACT', 'REMOTE', 'NONE', 'UNCLEAR', :t, :t, 'v')""")
			.param("id", jobId)
			.param("raw", rawId)
			.param("r", ref)
			.param("t", java.sql.Timestamp.from(t0))
			.update();

		Instant t1 = t0.plus(6, ChronoUnit.HOURS);
		assertThat(store.save(doc(ref, "v1"), t1)).isEqualTo(RawDocumentStore.Result.UNCHANGED);
		assertThat(state(rawId)).isEqualTo("DONE"); // no re-extraction queued
		assertThat(postingLastSeen(jobId)).isEqualTo(t1);

		Instant t2 = t1.plus(6, ChronoUnit.HOURS);
		assertThat(store.save(doc(ref, "v2"), t2)).isEqualTo(RawDocumentStore.Result.CHANGED);
		assertThat(state(rawId)).isEqualTo("PENDING");
		assertThat(jdbc.sql("select body from raw_document where id = :id").param("id", rawId).query(String.class).single())
			.isEqualTo("<p>v2</p>");
		assertThat(postingLastSeen(jobId)).isEqualTo(t2);
	}

	private RawDocument doc(String ref, String version) {
		return RawDocument.of("test", ref, "https://example.test/" + ref, t0, "text/html", "<p>" + version + "</p>");
	}

	private String state(long id) {
		return jdbc.sql("select extraction_state from raw_document where id = :id").param("id", id).query(String.class).single();
	}

	private Instant postingLastSeen(String id) {
		return jdbc.sql("select last_seen_at from job_posting where id = :id")
			.param("id", id)
			.query(java.sql.Timestamp.class)
			.single()
			.toInstant();
	}

}
