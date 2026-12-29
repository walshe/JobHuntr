package dev.jobhuntr.store;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import dev.jobhuntr.TestcontainersConfiguration;
import dev.jobhuntr.domain.JobStatus;
import dev.jobhuntr.embedding.LocalEmbedder;
import dev.jobhuntr.extraction.ExtractionService;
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
	JobStatusService statuses;

	@Autowired
	JobDetails details;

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

		// The job now reads as a Kotlin role, whose job is shortlisted: it joins that job (the triaged one
		// stays the job, though this posting was seen first), and its Java copy becomes the Java job.
		status(other, "SHORTLISTED", 4);
		rewrite(raw, "Acme", "Kotlin Developer", "CONTRACT", "x");
		assertThat(duplicateOf(other)).isNull();
		assertThat(duplicateOf(job)).isEqualTo(other);
		assertThat(duplicateOf(otherCopy)).isEqualTo(other);
		assertThat(duplicateOf(copy)).isNull();
		assertThat(duplicateOf(write("Acme", "Java Developer", "CONTRACT", "z", 5))).isEqualTo(copy);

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
	void reExtractionNeverHidesATriagedJobBehindANewOne() {
		String earlierNew = write("Acme", "Java Developer", "CONTRACT", "x", 0);
		String shortlisted = write("Acme Ltd", "Java Developer", "CONTRACT", "y", 1);
		status(shortlisted, "SHORTLISTED", 2);

		// A new prompt now reads the company as "Acme".
		rewrite(rawOf(shortlisted), "Acme", "Java Developer", "CONTRACT", "y");

		assertThat(duplicateOf(shortlisted)).isNull();
		assertThat(duplicateOf(earlierNew)).isEqualTo(shortlisted);
	}

	@Test
	void backfillPrefersAnOlderTriagedPostingToOneWrittenSinceTheUpgrade() {
		String dismissed = write("Acme", "Java Developer", "CONTRACT", "x", 0);
		status(dismissed, "DISMISSED", 1);
		jdbc.sql("update job_posting set match_key = null, duplicate_of = null").update();
		// Extracted after the upgrade but before the backfill ran: keyed, and the job of its key so far.
		String fresh = write("Acme", "Java Developer", "CONTRACT", "y", 2);
		assertThat(duplicateOf(fresh)).isNull();

		backfill.run();

		assertThat(duplicateOf(dismissed)).isNull();
		assertThat(duplicateOf(fresh)).isEqualTo(dismissed);
	}

	@Test
	void backfillWithoutStatusesPicksTheFirstSeen() {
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
		// Postings keyed since the upgrade are in the group too; the first seen is the job.
		assertThat(duplicateOf(unkeyed)).isNull();
		assertThat(duplicateOf(keyedJob)).isEqualTo(unkeyed);
	}

	@Test
	void copiesCarryTheJobsStatusSoAResetSticks() {
		String dismissedCopy = write("Acme", "Java Developer", "CONTRACT", "x", 0);
		String job = write("Acme", "Java Developer", "CONTRACT", "y", 1);
		status(dismissedCopy, "DISMISSED", 2);
		status(job, "SHORTLISTED", 3);
		jdbc.sql("update job_posting set match_key = null, duplicate_of = null").update();
		backfill.run();
		assertThat(duplicateOf(dismissedCopy)).isEqualTo(job);
		assertThat(statusOf(dismissedCopy)).isEqualTo("SHORTLISTED");

		// The user resets the job; a new listing then arrives. The job stays the job, and stays NEW.
		statuses.setStatus(List.of(job), JobStatus.NEW, null);
		assertThat(statusOf(dismissedCopy)).isEqualTo("NEW");
		String later = write("Acme", "Java Developer", "CONTRACT", "z", 4);

		assertThat(duplicateOf(job)).isNull();
		assertThat(duplicateOf(dismissedCopy)).isEqualTo(job);
		assertThat(duplicateOf(later)).isEqualTo(job);
		assertThat(statusOf(later)).isEqualTo("NEW");
	}

	@Test
	void aNewCopyTakesItsJobsStatus() {
		String job = write("Acme", "Java Developer", "CONTRACT", "x", 0);
		statuses.setStatus(List.of(job), JobStatus.APPLIED, null);

		String copy = write("Acme", "Java Developer", "CONTRACT", "y", 1);

		assertThat(duplicateOf(copy)).isEqualTo(job);
		assertThat(statusOf(copy)).isEqualTo("APPLIED");
	}

	@Test
	void aClosedListingHandsItsJobToALiveOneWithStatusAndHistory() {
		String job = write("Acme", "Java Developer", "CONTRACT", "x", 0);
		String copy1 = write("Acme", "Java Developer", "CONTRACT", "y", 1);
		String copy2 = write("Acme", "Java Developer", "CONTRACT", "z", 2);
		statuses.setStatus(List.of(job), JobStatus.SHORTLISTED, "call them");

		close(job);

		assertThat(duplicateOf(copy1)).isNull();
		assertThat(duplicateOf(job)).isEqualTo(copy1);
		assertThat(duplicateOf(copy2)).isEqualTo(copy1);
		assertThat(statusOf(copy1)).isEqualTo("SHORTLISTED");
		JobDetails.Detail d = details.find(copy1).orElseThrow();
		assertThat(d.history()).extracting(JobDetails.StatusEvent::note).containsExactly("call them");
		assertThat(d.listings()).as("the closed listing is not offered").hasSize(2);
		// The id the user knows still works.
		assertThat(details.jobOf(job)).contains(copy1);

		// The live job's key changes: its closed listing, with the history, goes along; the other copy,
		// which the user never decided on, is a NEW job.
		rewrite(rawOf(copy1), "Acme", "Kotlin Developer", "CONTRACT", "y");
		assertThat(statusOf(copy1)).isEqualTo("SHORTLISTED");
		assertThat(duplicateOf(job)).isEqualTo(copy1);
		assertThat(duplicateOf(copy2)).isNull();
		assertThat(statusOf(copy2)).isEqualTo("NEW");
	}

	@Test
	void aClosedListingThatIsAJobAgainIsNotHidden() {
		String job = write("Acme", "Java Developer", "CONTRACT", "x", 0);
		String copy = write("Acme", "Java Developer", "CONTRACT", "y", 1);
		close(job);
		close(copy);
		assertThat(duplicateOf(copy)).isNull();

		rewrite(rawOf(job), "Acme", "Java Developer", "CONTRACT", "x");

		assertThat(duplicateOf(job)).isNull();
		assertThat(duplicateOf(copy)).isEqualTo(job);
	}

	@Test
	void aCopyThatLeavesDoesNotTakeItsOldJobsStatusAlong() {
		String dismissed = write("Acme", "Java Developer", "CONTRACT", "x", 0);
		statuses.setStatus(List.of(dismissed), JobStatus.DISMISSED, null);
		String copy = write("Acme", "Java Developer", "CONTRACT", "y", 1);
		String neverSeen = write("Acme", "Kotlin Developer", "CONTRACT", "z", 2);
		assertThat(statusOf(copy)).isEqualTo("DISMISSED");

		rewrite(rawOf(copy), "Acme", "Kotlin Developer", "CONTRACT", "y");

		assertThat(duplicateOf(neverSeen)).isNull();
		assertThat(statusOf(neverSeen)).isEqualTo("NEW");
		assertThat(duplicateOf(copy)).isEqualTo(neverSeen);
		assertThat(statusOf(copy)).isEqualTo("NEW");
		assertThat(statusOf(dismissed)).isEqualTo("DISMISSED");
	}

	@Test
	void aCopyThatLeavesKeepsADecisionMadeOnIt() {
		String copy = write("Acme Ltd", "Java Developer", "CONTRACT", "x", 0);
		statuses.setStatus(List.of(copy), JobStatus.APPLIED, null);
		String job = write("Acme", "Java Developer", "CONTRACT", "y", 1);
		status(job, "DISMISSED", 20);
		rewrite(rawOf(copy), "Acme", "Java Developer", "CONTRACT", "x");
		assertThat(duplicateOf(copy)).isEqualTo(job);
		assertThat(statusOf(copy)).isEqualTo("DISMISSED");

		rewrite(rawOf(copy), "Acme", "Scala Developer", "CONTRACT", "x");

		assertThat(duplicateOf(copy)).isNull();
		assertThat(statusOf(copy)).isEqualTo("APPLIED");
	}

	@Test
	void copiesLeftBehindByADismissedJobAreNotHidden() {
		String job = write("Acme", "Java Developer", "CONTRACT", "x", 0);
		String copy = write("Acme", "Java Developer", "CONTRACT", "y", 1);
		statuses.setStatus(List.of(job), JobStatus.DISMISSED, null);

		rewrite(rawOf(job), "Acme", "Kotlin Developer", "CONTRACT", "x");

		assertThat(statusOf(job)).isEqualTo("DISMISSED");
		assertThat(duplicateOf(copy)).isNull();
		assertThat(statusOf(copy)).isEqualTo("NEW");
	}

	@Test
	void backfillNeverMakesAClosedListingTheJobOfALiveOne() {
		String closed = write("Acme", "Java Developer", "CONTRACT", "x", 0);
		String live = write("Acme", "Java Developer", "CONTRACT", "y", 1);
		status(closed, "SHORTLISTED", 2);
		flag(closed);
		jdbc.sql("update job_posting set match_key = null, duplicate_of = null").update();
		jdbc.sql("update job_posting set status = 'NEW' where id = :id").param("id", live).update();

		backfill.run();

		assertThat(duplicateOf(live)).isNull();
		assertThat(duplicateOf(closed)).isEqualTo(live);
		assertThat(statusOf(live)).isEqualTo("SHORTLISTED");
	}

	@Test
	void historyShowsTheChangesMadeOnEveryPosting() {
		String a = write("Acme Ltd", "Java Developer", "CONTRACT", "x", 0);
		String b = write("Acme", "Java Developer", "CONTRACT", "y", 1);
		status(a, "APPLIED", 2);
		status(b, "SHORTLISTED", 3);

		rewrite(rawOf(a), "Acme", "Java Developer", "CONTRACT", "x");

		assertThat(duplicateOf(a)).isEqualTo(b);
		assertThat(details.find(b).orElseThrow().history()).extracting(JobDetails.StatusEvent::status)
			.containsExactly("APPLIED", "SHORTLISTED");
	}

	@Test
	void startupRepairsLinksMadeByAnEarlierVersion() {
		String dismissed = write("Acme", "Java Developer", "CONTRACT", "x", 0);
		String staleNew = write("Acme", "Java Developer", "CONTRACT", "y", 1);
		String closed = write("Acme", "Go Developer", "CONTRACT", "x", 0);
		String live = write("Acme", "Go Developer", "CONTRACT", "y", 1);
		String reset = write("Acme", "PHP Developer", "CONTRACT", "x", 0);
		String staleDismissed = write("Acme", "PHP Developer", "CONTRACT", "y", 1);
		status(dismissed, "DISMISSED", 2);
		status(staleDismissed, "DISMISSED", 2);
		status(reset, "NEW", 3);
		String untouched = write("Acme", "Rust Developer", "CONTRACT", "x", 0);
		String decidedCopy = write("Acme", "Rust Developer", "CONTRACT", "y", 1);
		status(decidedCopy, "SHORTLISTED", 2); // that version set a copy's own status
		flag(closed);

		backfill.run();

		assertThat(statusOf(staleNew)).isEqualTo("DISMISSED");
		assertThat(duplicateOf(live)).isNull();
		assertThat(duplicateOf(closed)).isEqualTo(live);
		assertThat(duplicateOf(staleDismissed)).isEqualTo(reset);
		assertThat(statusOf(staleDismissed)).isEqualTo("NEW");
		assertThat(statusOf(untouched)).isEqualTo("SHORTLISTED");
		assertThat(statusOf(decidedCopy)).isEqualTo("SHORTLISTED");
	}

	@Test
	void aClosedListingThatBecomesAnotherJobTakesItsDecisionAlong() {
		String closed = write("Acme", "Java Developer", "CONTRACT", "x", 0);
		String live = write("Acme", "Java Developer", "CONTRACT", "y", 1);
		statuses.setStatus(List.of(closed), JobStatus.DISMISSED, null);
		close(closed);
		assertThat(statusOf(live)).isEqualTo("DISMISSED");

		rewrite(rawOf(closed), "Acme", "Kotlin Developer", "CONTRACT", "x");

		assertThat(statusOf(closed)).isEqualTo("DISMISSED");
		assertThat(duplicateOf(live)).isNull();
		assertThat(statusOf(live)).isEqualTo("NEW");
	}

	@Test
	void aLaterDecisionOnTheLiveJobStaysWhenItsClosedListingLeaves() {
		String closed = write("Acme", "Java Developer", "CONTRACT", "x", 0);
		String live = write("Acme", "Java Developer", "CONTRACT", "y", 1);
		status(closed, "SHORTLISTED", 2);
		close(closed);
		statuses.setStatus(List.of(live), JobStatus.APPLIED, null);

		rewrite(rawOf(closed), "Acme", "Kotlin Developer", "CONTRACT", "x");

		assertThat(statusOf(live)).isEqualTo("APPLIED");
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

	/** The posting's source no longer describes a job, as extraction records it. */
	void close(String id) {
		flag(id);
		postings.relinkClosed(rawOf(id));
	}

	void flag(String id) {
		jdbc.sql("update job_posting set extraction_warnings = array[:w] where id = :id")
			.param("w", ExtractionService.NOT_A_JOB_WARNING)
			.param("id", id)
			.update();
	}

	String duplicateOf(String id) {
		return jdbc.sql("select duplicate_of from job_posting where id = :id")
			.param("id", id)
			.query((rs, n) -> rs.getString(1))
			.list()
			.getFirst();
	}

	String statusOf(String id) {
		return jdbc.sql("select status from job_posting where id = :id").param("id", id).query(String.class).single();
	}

	String matchKey(String id) {
		return jdbc.sql("select match_key from job_posting where id = :id").param("id", id).query(String.class).single();
	}

	long rawOf(String id) {
		return jdbc.sql("select raw_document_id from job_posting where id = :id").param("id", id).query(Long.class).single();
	}

}
