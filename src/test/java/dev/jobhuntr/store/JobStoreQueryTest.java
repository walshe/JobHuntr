package dev.jobhuntr.store;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

import dev.jobhuntr.TestcontainersConfiguration;
import dev.jobhuntr.domain.Engagement;
import dev.jobhuntr.domain.JobStatus;
import dev.jobhuntr.domain.WorkMode;
import dev.jobhuntr.embedding.LocalEmbedder;
import dev.jobhuntr.extraction.ExtractionService;
import dev.jobhuntr.normalise.Regions;
import dev.jobhuntr.store.JobQuery.Sort;
import dev.jobhuntr.store.JobStatusService.StatusChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Job store queries and status changes against Postgres + pgvector (job-store spec scenarios). Each test
 * runs in a rolled-back transaction that starts from an empty posting table.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(TestcontainersConfiguration.class)
@Transactional
class JobStoreQueryTest {

	@Autowired
	JobSearch search;

	@Autowired
	JobStatusService statuses;

	@Autowired
	PostingStore postings;

	@Autowired
	LocalEmbedder embedder;

	@Autowired
	Regions regions;

	@Autowired
	JdbcClient jdbc;

	static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MICROS);

	int seq;

	@BeforeEach
	void emptyStore() {
		jdbc.sql("delete from job_posting").update();
	}

	// --- Filtered query ---------------------------------------------------------------------------

	@Test
	void workModeFilterIncludesUnknownOnlyWithUnclear() {
		String remote = add(p -> p.workMode("REMOTE"));
		add(p -> p.workMode("HYBRID"));
		add(p -> p.workMode("ONSITE"));
		String unknown = add(p -> p.workMode("UNKNOWN"));

		assertThat(ids(query(q -> q.workModes(WorkMode.REMOTE).includeUnclear(false)))).containsExactly(remote);
		assertThat(ids(query(q -> q.workModes(WorkMode.REMOTE).includeUnclear(true))))
			.containsExactlyInAnyOrder(remote, unknown);
	}

	@Test
	void eligibilityForIrelandUsesRegionTokens() {
		String worldwide = add(p -> p.scope("WORLDWIDE"));
		String eu = add(p -> p.scope("REGION_RESTRICTED").regions("EU"));
		String emea = add(p -> p.scope("REGION_RESTRICTED").regions("EMEA"));
		String ieAndUs = add(p -> p.scope("REGION_RESTRICTED").regions("US", "IE"));
		String timezone = add(p -> p.scope("TIMEZONE_RESTRICTED"));
		add(p -> p.scope("REGION_RESTRICTED").regions("US"));
		add(p -> p.scope("REGION_RESTRICTED").regions("GB"));
		add(p -> p.scope("REGION_RESTRICTED").regions("AMERICAS"));
		String unclear = add(p -> p.scope("UNCLEAR"));

		assertThat(ids(query(q -> q.eligibleFor("IE").includeUnclear(false))))
			.containsExactlyInAnyOrder(worldwide, eu, emea, ieAndUs, timezone);
		assertThat(ids(query(q -> q.eligibleFor("ie").includeUnclear(true))))
			.containsExactlyInAnyOrder(worldwide, eu, emea, ieAndUs, timezone, unclear);
	}

	@Test
	void severalCountriesKeepPostingsOpenToAnyOfThem() {
		String eu = add(p -> p.scope("REGION_RESTRICTED").regions("EU"));
		String gb = add(p -> p.scope("REGION_RESTRICTED").regions("GB"));
		add(p -> p.scope("REGION_RESTRICTED").regions("US"));

		assertThat(ids(query(q -> q.eligibleFor("IE")))).containsExactly(eu);
		assertThat(ids(query(q -> q.eligibleFor("IE", "GB")))).containsExactlyInAnyOrder(eu, gb);
	}

	@Test
	void withoutCountryUnclearScopeIsDroppedOnlyWhenAsked() {
		String clear = add(p -> p.scope("REGION_RESTRICTED").regions("US"));
		String unclear = add(p -> p.scope("UNCLEAR"));

		assertThat(ids(query(q -> q.includeUnclear(true)))).containsExactlyInAnyOrder(clear, unclear);
		assertThat(ids(query(q -> q.includeUnclear(false)))).containsExactly(clear);
	}

	@Test
	void minRateIncludesUnratedOnlyWhenAsked() {
		String high = add(p -> p.usd(600, "STATED"));
		String exact = add(p -> p.usd(500, "INFERRED"));
		add(p -> p.usd(400, "STATED"));
		String unrated = add(p -> p.usd(null, "NONE"));

		assertThat(ids(query(q -> q.minRate(500).includeUnrated(true)))).containsExactlyInAnyOrder(high, exact,
				unrated);
		assertThat(ids(query(q -> q.minRate(500).includeUnrated(false)))).containsExactlyInAnyOrder(high, exact);
	}

	@Test
	void engagementStatusSkillsAndRecencyFilters() {
		String contract = add(p -> p.engagement("CONTRACT").skills("java", "kafka").seen(NOW.minus(Duration.ofDays(2))));
		add(p -> p.engagement("PERMANENT").skills("java"));
		add(p -> p.engagement("FREELANCE").skills("react").seen(NOW.minus(Duration.ofDays(30))));
		String dismissed = add(p -> p.engagement("CONTRACT").skills("go").status("DISMISSED"));

		assertThat(ids(query(q -> q.engagements(Engagement.CONTRACT)))).containsExactlyInAnyOrder(contract,
				dismissed);
		assertThat(ids(query(q -> q.statuses(JobStatus.DISMISSED)))).containsExactly(dismissed);
		assertThat(ids(query(q -> q.skills("kafka", "react")))).hasSize(2).contains(contract);
		assertThat(ids(query(q -> q.firstSeenAfter(NOW.minus(Duration.ofDays(7)))))).hasSize(3)
			.contains(contract);
	}

	@Test
	void oldUnreviewedJobsAreLeftOut() {
		Instant cutoff = NOW.minus(Duration.ofDays(14));
		Instant old = NOW.minus(Duration.ofDays(40));
		String recent = add(p -> p.posted(cutoff));
		add(p -> p.posted(cutoff.minusSeconds(1)));
		String applied = add(p -> p.posted(old).status("APPLIED"));
		String undatedRecent = add(p -> p);
		add(p -> p.seen(old));

		JobPage page = query(q -> q.postedSince(cutoff));
		assertThat(ids(page)).containsExactlyInAnyOrder(recent, applied, undatedRecent);
		assertThat(page.total()).isEqualTo(3);
		assertThat(ids(query(q -> q))).hasSize(5);
	}

	@Test
	void aRecentRepostKeepsAnOldJob() {
		Instant cutoff = NOW.minus(Duration.ofDays(14));
		String job = add(p -> p.posted(NOW.minus(Duration.ofDays(40))));
		String repost = add(p -> p.posted(NOW));
		jdbc.sql("update job_posting set duplicate_of = :job where id = :id").param("job", job).param("id", repost).update();

		assertThat(ids(query(q -> q.postedSince(cutoff)))).containsExactly(job);

		// A repost whose source no longer describes a job doesn't count.
		jdbc.sql("update job_posting set extraction_warnings = array[:w] where id = :id")
			.param("w", ExtractionService.NOT_A_JOB_WARNING)
			.param("id", repost)
			.update();
		assertThat(ids(query(q -> q.postedSince(cutoff)))).isEmpty();
	}

	@Test
	void postingsThatAreNotJobsAreHidden() {
		String job = add(p -> p);
		String notAJob = add(p -> p);
		jdbc.sql("update job_posting set extraction_warnings = array[:w] where id = :id")
			.param("w", ExtractionService.NOT_A_JOB_WARNING)
			.param("id", notAJob)
			.update();

		JobPage page = query(q -> q);
		assertThat(ids(page)).containsExactly(job);
		assertThat(page.total()).isEqualTo(1);

		// Nor does a closed copy count as a listing.
		jdbc.sql("update job_posting set duplicate_of = :job where id = :id").param("job", job).param("id", notAJob).update();
		assertThat(query(q -> q).rows().getFirst().listings()).isEqualTo(1);
	}

	// --- Semantic query ---------------------------------------------------------------------------

	@Test
	void semanticQueryRanksByMeaningWithinFilters() {
		String kafka = add(p -> p.title("Kafka streaming platform engineer").skills("kafka", "java")
			.summary("Build event streaming pipelines with Kafka and Flink"));
		String react = add(p -> p.title("React frontend developer").skills("react", "typescript")
			.summary("Build UI components for a design system"));
		add(p -> p.title("Kafka consultant, onsite").workMode("ONSITE").skills("kafka"));

		JobPage page = query(q -> q.text("event streaming with kafka").workModes(WorkMode.REMOTE));
		assertThat(ids(page)).containsExactly(kafka, react);
		assertThat(page.rows().get(0).distance()).isLessThan(page.rows().get(1).distance());
	}

	@Test
	void relevanceNeedsAQuery() {
		assertThatThrownBy(() -> new JobQuery(null, null, null, null, null, true, null, true, null, null, null,
				Sort.RELEVANCE, 10, null))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("needs a query");
	}

	@Test
	void sortsByRateWithUnratedLast() {
		String low = add(p -> p.usd(300, "STATED"));
		String unrated = add(p -> p.usd(null, "NONE"));
		String high = add(p -> p.usd(900, "STATED"));

		assertThat(ids(query(q -> q.sort(Sort.RATE)))).containsExactly(high, low, unrated);
	}

	// --- Pagination -------------------------------------------------------------------------------

	@Test
	void pagesNeverRepeatForEachSort() {
		List<String> all = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			int n = i;
			// Shared timestamps and rates force the id tie-breaker; some postings have no rate.
			all.add(add(p -> p.title("Java contract " + n)
				.seen(NOW.minus(Duration.ofHours(n / 2)))
				.usd(n % 3 == 0 ? null : (n % 2) * 100 + 400, n % 3 == 0 ? "NONE" : "STATED")));
		}
		for (Q base : List.of(new Q().sort(Sort.NEWEST), new Q().sort(Sort.RATE), new Q().text("java contractor"))) {
			List<String> seen = new ArrayList<>();
			String cursor = null;
			int pages = 0;
			do {
				JobPage page = search.search(base.limit(3).cursor(cursor).build());
				assertThat(page.total()).isEqualTo(8);
				assertThat(ids(page)).noneMatch(seen::contains);
				seen.addAll(ids(page));
				cursor = page.nextCursor();
				pages++;
			}
			while (cursor != null);
			assertThat(pages).as(base.build().effectiveSort().name()).isEqualTo(3);
			assertThat(seen).containsExactlyInAnyOrderElementsOf(all);
		}
	}

	@Test
	void newPostingsDoNotShiftLaterPages() {
		for (int i = 0; i < 4; i++) {
			int n = i;
			add(p -> p.seen(NOW.minus(Duration.ofHours(n))));
		}
		JobPage first = query(q -> q.limit(2));
		add(p -> p.seen(NOW.plus(Duration.ofMinutes(1)))); // newer than everything: belongs on page 1
		JobPage second = search.search(new Q().limit(2).cursor(first.nextCursor()).build());

		assertThat(ids(second)).hasSize(2).doesNotContainAnyElementsOf(ids(first));
	}

	@Test
	void cursorMustMatchItsQuery() {
		add(p -> p);
		add(p -> p);
		String cursor = query(q -> q.limit(1)).nextCursor();

		assertThatThrownBy(() -> search.search(new Q().limit(1).sort(Sort.RATE).cursor(cursor).build()))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("different query");
		assertThatThrownBy(() -> search.search(new Q().cursor("not-a-cursor").build()))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("not valid");
	}

	// --- Status lifecycle -------------------------------------------------------------------------

	@Test
	void statusChangeRecordsEventWithNote() {
		String id = add(p -> p);

		assertThat(statuses.setStatus(List.of(id), JobStatus.SHORTLISTED, "good fit").updated()).containsExactly(id);
		assertThat(status(id)).isEqualTo("SHORTLISTED");
		assertThat(jdbc.sql("select status || ':' || note from job_status_event where job_id = :id")
			.param("id", id)
			.query(String.class)
			.list()).containsExactly("SHORTLISTED:good fit");
	}

	@Test
	void sameStatusIsANoOp() {
		String id = add(p -> p.status("SHORTLISTED"));

		StatusChange change = statuses.setStatus(List.of(id), JobStatus.SHORTLISTED, null);
		assertThat(change.unchanged()).containsExactly(id);
		assertThat(change.updated()).isEmpty();
		assertThat(events(id)).isZero();
	}

	@Test
	void mixedBatchAndSafeRetry() {
		String a = add(p -> p);
		String b = add(p -> p.status("DISMISSED"));

		StatusChange first = statuses.setStatus(List.of(a, b, "jp_missin", "bogus", a), JobStatus.DISMISSED,
				"US only");
		assertThat(first.updated()).containsExactly(a);
		assertThat(first.unchanged()).containsExactly(b);
		assertThat(first.notFound()).containsExactly("jp_missin", "bogus");

		StatusChange retry = statuses.setStatus(List.of(a, b), JobStatus.DISMISSED, "US only");
		assertThat(retry.updated()).isEmpty();
		assertThat(retry.unchanged()).containsExactly(a, b);
		assertThat(events(a)).isEqualTo(1);
		assertThat(events(b)).isZero();
	}

	@Test
	void anyStatusCanFollowAnyOther() {
		String id = add(p -> p.status("REJECTED"));
		for (JobStatus s : List.of(JobStatus.NEW, JobStatus.OFFER, JobStatus.APPLIED)) {
			assertThat(statuses.setStatus(List.of(id), s, null).updated()).containsExactly(id);
		}
		assertThat(events(id)).isEqualTo(3);
	}

	@Test
	void regionCoveringIncludesNestedTokens() {
		assertThat(regions.covering("IE")).contains("IE", "EU", "EEA", "EMEA").doesNotContain("AMERICAS");
		assertThat(regions.covering("MX")).contains("MX", "NORTH_AMERICA", "LATAM", "AMERICAS");
	}

	// --- Helpers ----------------------------------------------------------------------------------

	/** A posting under construction, defaulting to a remote worldwide contract seen now. */
	static final class P {

		String title = "Java contractor";
		String engagement = "CONTRACT";
		String workMode = "REMOTE";
		String scope = "WORLDWIDE";
		List<String> regions = List.of();
		BigDecimal usd;
		String confidence = "NONE";
		List<String> skills = List.of("java");
		String summary = "Backend contract role";
		String status = "NEW";
		Instant seen = NOW;
		Instant posted;

		P title(String t) { title = t; return this; }
		P engagement(String e) { engagement = e; return this; }
		P workMode(String m) { workMode = m; return this; }
		P scope(String s) { scope = s; return this; }
		P regions(String... r) { regions = List.of(r); return this; }
		P usd(Integer v, String c) { usd = v == null ? null : BigDecimal.valueOf(v); confidence = c; return this; }
		P skills(String... s) { skills = List.of(s); return this; }
		P summary(String s) { summary = s; return this; }
		P status(String s) { status = s; return this; }
		P posted(Instant t) { posted = t; return this; }
		P seen(Instant t) { seen = t; return this; }

	}

	/** Builder for queries: no filters, include unclear and unrated, page size 20. */
	static final class Q {

		String text;
		List<String> skills;
		List<Engagement> engagements;
		List<WorkMode> workModes;
		List<String> eligibleFor;
		boolean includeUnclear = true;
		Integer minRate;
		boolean includeUnrated = true;
		List<JobStatus> statuses;
		Instant firstSeenAfter;
		Instant postedSince;
		Sort sort;
		int limit = 20;
		String cursor;

		Q text(String t) { text = t; return this; }
		Q skills(String... s) { skills = List.of(s); return this; }
		Q engagements(Engagement... e) { engagements = List.of(e); return this; }
		Q workModes(WorkMode... m) { workModes = List.of(m); return this; }
		Q eligibleFor(String... c) { eligibleFor = List.of(c); return this; }
		Q includeUnclear(boolean b) { includeUnclear = b; return this; }
		Q minRate(int r) { minRate = r; return this; }
		Q includeUnrated(boolean b) { includeUnrated = b; return this; }
		Q statuses(JobStatus... s) { statuses = List.of(s); return this; }
		Q firstSeenAfter(Instant t) { firstSeenAfter = t; return this; }
		Q postedSince(Instant t) { postedSince = t; return this; }
		Q sort(Sort s) { sort = s; return this; }
		Q limit(int l) { limit = l; return this; }
		Q cursor(String c) { cursor = c; return this; }

		JobQuery build() {
			return new JobQuery(text, skills, engagements, workModes, eligibleFor, includeUnclear, minRate,
					includeUnrated, statuses, firstSeenAfter, postedSince, sort, limit, cursor);
		}

	}

	JobPage query(UnaryOperator<Q> q) {
		return search.search(q.apply(new Q()).build());
	}

	/** Stores a posting through the real upsert path (with a real embedding) and returns its id. */
	String add(UnaryOperator<P> customise) {
		P p = customise.apply(new P());
		String ref = "q-" + (++seq) + "-" + System.nanoTime();
		long rawId = jdbc.sql("""
				insert into raw_document (source, source_ref, url, fetched_at, last_seen_at, content_type, body, content_hash)
				values ('test', :r, 'https://example.test', :t, :t, 'text/plain', 'job', 'h')
				returning id""")
			.param("r", ref)
			.param("t", Timestamp.from(p.seen))
			.query(Long.class)
			.single();
		// A company of its own, so test postings are never copies of each other (duplicate-postings).
		NormalisedPosting posting = new NormalisedPosting(p.title, "Acme " + seq, p.engagement, p.workMode, null, null,
				null, null, null, p.usd, p.confidence, p.scope, p.regions, null, p.skills, p.summary, "desc", p.posted,
				List.of());
		postings.upsert(rawId, "test", ref, "https://example.test", posting, embedder.embed(posting.embeddingText()),
				"test-v1", p.seen, p.seen);
		String id = jdbc.sql("select id from job_posting where raw_document_id = :raw")
			.param("raw", rawId)
			.query(String.class)
			.single();
		jdbc.sql("update job_posting set status = :s where id = :id").param("s", p.status).param("id", id).update();
		return id;
	}

	static List<String> ids(JobPage page) {
		return page.rows().stream().map(JobRow::id).toList();
	}

	String status(String id) {
		return jdbc.sql("select status from job_posting where id = :id").param("id", id).query(String.class).single();
	}

	long events(String id) {
		return jdbc.sql("select count(*) from job_status_event where job_id = :id")
			.param("id", id)
			.query(Long.class)
			.single();
	}

}
