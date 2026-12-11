package dev.jobhuntr.store;

import java.time.Instant;
import java.sql.Timestamp;
import java.util.Arrays;

import dev.jobhuntr.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Flyway V1 applies on pgvector and enforces the design D6 constraints. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(TestcontainersConfiguration.class)
@Transactional
class SchemaTest {

	@Autowired
	JdbcClient jdbc;

	@Test
	void vectorExtensionAndTablesExist() {
		assertThat(jdbc.sql("select extversion from pg_extension where extname = 'vector'").query(String.class).single())
			.isNotBlank();
		assertThat(jdbc.sql("select tablename from pg_tables where schemaname = 'public' and tablename <> 'flyway_schema_history' order by 1")
			.query(String.class)
			.list()).containsExactly("ingestion_run", "ingestion_run_source", "job_posting", "job_status_event", "raw_document");
	}

	@Test
	void postingWithEmbeddingRoundTripsAndIsSearchable() {
		long rawId = insertRaw("remotive", "123");
		insertPosting(JobIds.next(), rawId, "remotive", "123", vector(0.1f));
		String nearest = jdbc.sql("select source_ref from job_posting order by embedding <=> cast(:q as vector) limit 1")
			.param("q", vector(0.1f))
			.query(String.class)
			.single();
		assertThat(nearest).isEqualTo("123");
	}

	@Test
	void rawDocumentsAreUniquePerSourceAndRef() {
		insertRaw("hn", "1");
		assertThatThrownBy(() -> insertRaw("hn", "1")).isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void malformedPostingIdIsRejected() {
		long rawId = insertRaw("hn", "2");
		assertThatThrownBy(() -> insertPosting("job_123", rawId, "hn", "2", vector(0.2f)))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void unknownWorkModeIsRejected() {
		long rawId = insertRaw("hn", "3");
		assertThatThrownBy(() -> jdbc.sql("""
				insert into job_posting (id, raw_document_id, source, source_ref, title, engagement, work_mode,
				  rate_confidence, remote_scope, first_seen_at, last_seen_at, extractor_version)
				values (:id, :raw, 'hn', '3', 't', 'CONTRACT', 'SOMETIMES', 'NONE', 'UNCLEAR', now(), now(), 'v')""")
			.param("id", JobIds.next())
			.param("raw", rawId)
			.update()).isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void runIdsComeFromTheSequenceAndOrderNumerically() {
		for (int i = 0; i < 11; i++) {
			jdbc.sql("insert into ingestion_run (trigger) values ('MANUAL')").update();
		}
		String latest = jdbc.sql("select id from ingestion_run order by seq desc limit 1").query(String.class).single();
		long maxSeq = jdbc.sql("select max(seq) from ingestion_run").query(Long.class).single();
		assertThat(latest).isEqualTo("run_" + maxSeq).matches("^run_\\d+$");
		assertThat(maxSeq).isGreaterThanOrEqualTo(11);
	}

	private long insertRaw(String source, String ref) {
		return jdbc.sql("""
				insert into raw_document (source, source_ref, url, fetched_at, last_seen_at, content_type, body, content_hash)
				values (:s, :r, 'https://example.test', :t, :t, 'text/html', '<p>job</p>', 'h')
				returning id""")
			.param("s", source)
			.param("r", ref)
			.param("t", Timestamp.from(Instant.now()))
			.query(Long.class)
			.single();
	}

	private void insertPosting(String id, long rawId, String source, String ref, String embedding) {
		jdbc.sql("""
				insert into job_posting (id, raw_document_id, source, source_ref, title, engagement, work_mode,
				  rate_confidence, remote_scope, allowed_regions, skills, first_seen_at, last_seen_at,
				  extractor_version, embedding)
				values (:id, :raw, :s, :r, 'Java contractor', 'CONTRACT', 'REMOTE', 'NONE', 'REGION_RESTRICTED',
				  '{EU}', '{java,kafka}', now(), now(), 'extract-v1', cast(:e as vector))""")
			.param("id", id)
			.param("raw", rawId)
			.param("s", source)
			.param("r", ref)
			.param("e", embedding)
			.update();
	}

	private static String vector(float value) {
		float[] v = new float[384];
		Arrays.fill(v, value);
		v[0] = 1f;
		return Arrays.toString(v);
	}

}
