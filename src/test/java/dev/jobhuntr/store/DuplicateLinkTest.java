package dev.jobhuntr.store;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import dev.jobhuntr.TestcontainersConfiguration;
import dev.jobhuntr.embedding.LocalEmbedder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Linking copies to their job when postings are written, and the one-off backfill (job-store spec,
 * "Duplicate postings"). Each test runs in a rolled-back transaction from an empty posting table.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(TestcontainersConfiguration.class)
@Transactional
class DuplicateLinkTest {

	@Autowired
	PostingStore postings;

	@Autowired
	DuplicateBackfill backfill;

	@Autowired
	LocalEmbedder embedder;

	@Autowired
	JdbcClient jdbc;

	static final Instant T0 = Instant.now().truncatedTo(ChronoUnit.MICROS).minus(10, ChronoUnit.DAYS);

	static final float[] VECTOR = new float[384];

	int seq;

	@BeforeEach
	void emptyStore() {
		jdbc.sql("delete from job_posting").update();
	}

	@Test
	void sameJobInTwoCitiesIsLinkedToTheFirst() {
		String first = write("Example GmbH", "(IT) AI Architect (m/w/d)", "CONTRACT", "Berlin office.", 0);
		String second = write("example gmbh", "AI Architect (w/m/d)", "CONTRACT", "Munich office.", 1);
		String otherJob = write("Example GmbH", "Data Engineer", "CONTRACT", "Berlin office.", 2);

		assertThat(duplicateOf(first)).isNull();
		assertThat(duplicateOf(second)).isEqualTo(first);
		assertThat(duplicateOf(otherJob)).isNull();
		assertThat(matchKey(second)).isEqualTo(matchKey(first));
	}

	@Test
	void withoutACompanyOnlyTheSameDescriptionMatches() {
		String a = write(null, "Research Assistant", "CONTRACT", "Join our lab in Berlin.", 0);
		String sameText = write("", "Research Assistant", "CONTRACT", "join our lab in Berlin", 1);
		String otherText = write(null, "Research Assistant", "CONTRACT", "Join our lab in Munich.", 2);
		String noText = write(null, "Research Assistant", "CONTRACT", "", 3);
		String noTextEither = write(null, "Research Assistant", "CONTRACT", " ", 4);

		assertThat(duplicateOf(sameText)).isEqualTo(a);
		assertThat(duplicateOf(otherText)).isNull();
		assertThat(duplicateOf(noText)).isNull();
		assertThat(duplicateOf(noTextEither)).isNull();
		assertThat(matchKey(noText)).isEqualTo("none:" + noText);
	}

	@Test
	void repostOfADismissedJobIsLinkedToIt() {
		String job = write("Acme", "Java Developer", "CONTRACT", "x", 0);
		jdbc.sql("update job_posting set status = 'DISMISSED' where id = :id").param("id", job).update();

		String repost = write("Acme", "Java Developer", "CONTRACT", "reworded", 30);

		assertThat(duplicateOf(repost)).isEqualTo(job);
	}

	@Test
	void reExtractionRelinksWhenTheKeyChanges() {
		String job = write("Acme", "Java Developer", "CONTRACT", "x", 0);
		long raw = rawOf(job);
		String other = write("Acme", "Kotlin Developer", "CONTRACT", "x", 1);
		String otherCopy = write("Acme", "Kotlin Developer", "CONTRACT", "y", 2);
		String copy = write("Acme", "Java Developer", "CONTRACT", "y", 3);
		assertThat(duplicateOf(copy)).isEqualTo(job);
		assertThat(duplicateOf(otherCopy)).isEqualTo(other);

		// Same key on re-extraction: nothing moves.
		rewrite(raw, "Acme", "Java  Developer", "CONTRACT", "x");
		assertThat(duplicateOf(job)).isNull();
		assertThat(duplicateOf(copy)).isEqualTo(job);

		// The job now reads as a Kotlin role: it becomes a copy of that job and takes its copy along.
		rewrite(raw, "Acme", "Kotlin Developer", "CONTRACT", "x");
		assertThat(duplicateOf(job)).isEqualTo(other);
		assertThat(duplicateOf(copy)).isEqualTo(other);
		assertThat(duplicateOf(otherCopy)).isEqualTo(other);

		// A copy whose key no longer matches anything becomes a job of its own.
		rewrite(rawOf(otherCopy), "Acme", "Scala Developer", "CONTRACT", "y");
		assertThat(duplicateOf(otherCopy)).isNull();
	}

	@Test
	void backfillLinksStoredPostingsAndPrefersTheTriagedOne() {
		String earliest = write("Acme", "Java Developer", "CONTRACT", "a", 0);
		String shortlisted = write("Acme", "Java Developer", "CONTRACT", "b", 1);
		String dismissedLater = write("Acme", "Java Developer", "CONTRACT", "c", 2);
		String alone = write("Acme", "Go Developer", "CONTRACT", "d", 3);
		String loneA = write(null, "Analyst", "CONTRACT", "one", 4);
		String loneB = write(null, "Analyst", "CONTRACT", "two", 5);
		status(shortlisted, "SHORTLISTED", 6);
		status(dismissedLater, "DISMISSED", 7);
		// As stored before this change: no keys, no links.
		jdbc.sql("update job_posting set match_key = null, duplicate_of = null").update();

		DuplicateBackfill.Result r = backfill.run();

		// The most recent status change wins among triaged postings.
		assertThat(duplicateOf(dismissedLater)).isNull();
		assertThat(duplicateOf(earliest)).isEqualTo(dismissedLater);
		assertThat(duplicateOf(shortlisted)).isEqualTo(dismissedLater);
		assertThat(duplicateOf(alone)).isNull();
		assertThat(duplicateOf(loneA)).isNull();
		assertThat(duplicateOf(loneB)).isNull();
		assertThat(r).isEqualTo(new DuplicateBackfill.Result(6, 2));

		// Runs once: nothing is left without a key.
		assertThat(backfill.run()).isEqualTo(new DuplicateBackfill.Result(0, 0));
	}

	@Test
	void backfillWithoutStatusesPicksTheFirstSeenAndJoinsAnExistingJob() {
		String keyedJob = write("Acme", "Java Developer", "CONTRACT", "a", 5);
		String older = write("Acme", "Go Developer", "CONTRACT", "b", 0);
		String newer = write("Acme", "Go Developer", "CONTRACT", "c", 1);
		String unkeyed = write("Acme", "Java Developer", "CONTRACT", "d", 0);
		jdbc.sql("update job_posting set match_key = null, duplicate_of = null where id <> :id")
			.param("id", keyedJob)
			.update();

		backfill.run();

		assertThat(duplicateOf(older)).isNull();
		assertThat(duplicateOf(newer)).isEqualTo(older);
		// A job that already has the key stays the job, even though this posting was seen first.
		assertThat(duplicateOf(unkeyed)).isEqualTo(keyedJob);
	}

	// --- helpers ----------------------------------------------------------------------------------

	String write(String company, String title, String engagement, String description, int day) {
		Instant seen = T0.plus(day, ChronoUnit.DAYS);
		String ref = "d-" + (++seq) + "-" + System.nanoTime();
		long raw = jdbc.sql("""
				insert into raw_document (source, source_ref, url, fetched_at, last_seen_at, content_type, body, content_hash)
				values ('test', :r, 'https://example.test', :t, :t, 'text/plain', 'job', 'h')
				returning id""")
			.param("r", ref)
			.param("t", Timestamp.from(seen))
			.query(Long.class)
			.single();
		postings.upsert(raw, "test", ref, "https://example.test/" + ref, posting(company, title, engagement, description),
				VECTOR, "test-v1", seen, seen);
		return jdbc.sql("select id from job_posting where raw_document_id = :raw").param("raw", raw).query(String.class).single();
	}

	void rewrite(long raw, String company, String title, String engagement, String description) {
		String ref = jdbc.sql("select source_ref from raw_document where id = :raw").param("raw", raw).query(String.class).single();
		postings.upsert(raw, "test", ref, "https://example.test/" + ref, posting(company, title, engagement, description),
				VECTOR, "test-v2", T0, T0);
	}

	static NormalisedPosting posting(String company, String title, String engagement, String description) {
		return new NormalisedPosting(title, company, engagement, "REMOTE", null, null, null, null, null, null, "NONE",
				"WORLDWIDE", List.of(), null, List.of(), "summary", description, null, List.of());
	}

	void status(String id, String status, int day) {
		jdbc.sql("update job_posting set status = :s where id = :id").param("s", status).param("id", id).update();
		jdbc.sql("insert into job_status_event (job_id, status, at) values (:id, :s, :at)")
			.param("id", id)
			.param("s", status)
			.param("at", Timestamp.from(T0.plus(day, ChronoUnit.DAYS)))
			.update();
	}

	String duplicateOf(String id) {
		return jdbc.sql("select duplicate_of from job_posting where id = :id")
			.param("id", id)
			.query((rs, n) -> rs.getString(1))
			.list()
			.getFirst();
	}

	String matchKey(String id) {
		return jdbc.sql("select match_key from job_posting where id = :id").param("id", id).query(String.class).single();
	}

	long rawOf(String id) {
		return jdbc.sql("select raw_document_id from job_posting where id = :id").param("id", id).query(Long.class).single();
	}

}
