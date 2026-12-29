package dev.jobhuntr.extraction;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import dev.jobhuntr.TestcontainersConfiguration;
import dev.jobhuntr.domain.Engagement;
import dev.jobhuntr.domain.WorkMode;
import dev.jobhuntr.embedding.LocalEmbedder;
import dev.jobhuntr.extraction.ExtractedPosting.RateConfidence;
import dev.jobhuntr.extraction.ExtractedPosting.RatePeriod;
import dev.jobhuntr.extraction.ExtractedPosting.RemoteScope;
import dev.jobhuntr.ingestion.RawDocument;
import dev.jobhuntr.ingestion.RawDocumentStore;
import dev.jobhuntr.ingestion.run.SourceCounts;
import dev.jobhuntr.normalise.RateNormaliser;
import dev.jobhuntr.normalise.Regions;
import dev.jobhuntr.normalise.SkillNormaliser;
import dev.jobhuntr.store.PostingStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/** Extraction pipeline against a real database, with a scripted extractor (no LLM calls). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(TestcontainersConfiguration.class)
class ExtractionServiceTest {

	@Autowired
	RawDocumentStore raw;

	@Autowired
	RateNormaliser rates;

	@Autowired
	SkillNormaliser skills;

	@Autowired
	Regions regions;

	@Autowired
	LocalEmbedder embedder;

	@Autowired
	PostingStore postings;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	TransactionTemplate tx;

	/** Scripted extractor: maps a document to an outcome; version is settable. */
	static final class Scripted implements Extractor {

		String version = "test-v1";

		Function<RawDocument, LlmExtractor.Outcome> fn;

		Scripted(Function<RawDocument, LlmExtractor.Outcome> fn) {
			this.fn = fn;
		}

		public String version() {
			return version;
		}

		public LlmExtractor.Outcome extract(RawDocument doc) {
			return fn.apply(doc);
		}

	}

	ExtractionService service(Extractor e, boolean keySet) {
		return service(e, keySet, embedder, postings);
	}

	ExtractionService service(Extractor e, boolean keySet, LocalEmbedder emb, PostingStore store) {
		return new ExtractionService(e, new ExtractionConfigCheck(keySet ? "k" : ""), rates, skills, regions, emb,
				store, jdbc, tx, Clock.systemUTC(), 2);
	}

	String postingField(String source, String column) {
		return jdbc.sql("select " + column + "::text from job_posting where source = :s")
			.param("s", source)
			.query(String.class)
			.single();
	}

	static LlmExtractor.Outcome ok(String title, Double hourly) {
		return new LlmExtractor.Outcome(new ExtractedPosting(true, title, "Acme", Engagement.CONTRACT, WorkMode.REMOTE,
				hourly == null ? null : "$" + hourly + "/hour", hourly, hourly, hourly == null ? null : "usd",
				hourly == null ? null : RatePeriod.HOUR, hourly == null ? RateConfidence.NONE : RateConfidence.STATED,
				RemoteScope.REGION_RESTRICTED, List.of("UK", "eu"), null, List.of("K8s", "Java"), "A Java contract role",
				List.of()), 1, null, 0, 0, 0);
	}

	static final LlmExtractor.Outcome NOT_A_JOB = new LlmExtractor.Outcome(new ExtractedPosting(false, null, null, null,
			null, null, null, null, null, null, null, null, null, null, null, null, null), 1, null, 0, 0, 0);

	String source() {
		return "ext-" + System.nanoTime();
	}

	void store(String source, String ref, String body) {
		raw.save(RawDocument.of(source, ref, "https://example.test/" + ref, Instant.now(), "text/html", body),
				Instant.now());
	}

	String state(String source, String ref) {
		return jdbc.sql("select extraction_state from raw_document where source = :s and source_ref = :r")
			.param("s", source)
			.param("r", ref)
			.query(String.class)
			.single();
	}

	@Test
	void jobsNonJobsAndFailuresAreCountedAndMarked() {
		String src = source();
		store(src, "job", "<p>job</p>");
		store(src, "ad", "<p>ad</p>");
		store(src, "bad", "<p>bad</p>");
		Scripted e = new Scripted(d -> switch (d.sourceRef()) {
			case "job" -> ok("Java contractor", 90.0);
			case "ad" -> NOT_A_JOB;
			default -> new LlmExtractor.Outcome(null, 2, "invalid JSON twice", 0, 0, 0);
		});
		SourceCounts counts = new SourceCounts(src);
		List<String> problems = service(e, true).afterFetch("run_x", counts, m -> {
		});

		assertThat(problems).isEmpty();
		assertThat(counts.extracted).isEqualTo(1);
		assertThat(counts.newJobs).isEqualTo(1);
		assertThat(counts.failed).isEqualTo(1);
		assertThat(state(src, "job")).isEqualTo("DONE");
		assertThat(state(src, "ad")).isEqualTo("SKIPPED");
		assertThat(state(src, "bad")).isEqualTo("FAILED");

		var row = jdbc.sql("""
				select usd_day_est, currency, skills, allowed_regions, embedding is not null as has_embedding, extractor_version
				  from job_posting where source = :s""")
			.param("s", src)
			.query((rs, i) -> List.of(rs.getBigDecimal(1).toPlainString(), rs.getString(2), rs.getString(3),
					rs.getString(4), rs.getBoolean(5), rs.getString(6)))
			.single();
		assertThat(row).containsExactly("720.00", "USD", "{kubernetes,java}", "{GB,EU}", true, "test-v1");
	}

	@Test
	void withoutAnApiKeyNothingIsExtractedAndDocumentsStayPending() {
		String src = source();
		store(src, "job", "<p>job</p>");
		List<String> calls = new ArrayList<>();
		Scripted e = new Scripted(d -> {
			calls.add(d.sourceRef());
			return ok("x", null);
		});
		List<String> progress = new ArrayList<>();
		List<String> problems = service(e, false).afterFetch("run_x", new SourceCounts(src), progress::add);
		assertThat(calls).isEmpty();
		assertThat(problems).as("a missing key is not a source error").isEmpty();
		assertThat(progress).anyMatch(m -> m.contains("OPENROUTER_API_KEY"));
		assertThat(state(src, "job")).isEqualTo("PENDING");
	}

	@Test
	void reextractionKeepsIdStatusAndFirstSeen() {
		String src = source();
		store(src, "job", "<p>job</p>");
		Scripted e = new Scripted(d -> ok("Old title", null));
		ExtractionService svc = service(e, true);
		svc.afterFetch("run_x", new SourceCounts(src), m -> {
		});
		var before = jdbc.sql("select id, first_seen_at from job_posting where source = :s")
			.param("s", src)
			.query((rs, i) -> List.of(rs.getString(1), rs.getTimestamp(2)))
			.single();
		jdbc.sql("update job_posting set status = 'SHORTLISTED' where id = :id").param("id", before.get(0)).update();

		e.version = "test-v2";
		e.fn = d -> ok("New title", 100.0);
		assertThat(svc.requeueOutdated(List.of(src))).isEqualTo(1);
		assertThat(state(src, "job")).isEqualTo("PENDING");
		SourceCounts counts = new SourceCounts(src);
		svc.afterFetch("run_y", counts, m -> {
		});

		assertThat(counts.extracted).isEqualTo(1);
		assertThat(counts.newJobs).isZero();
		var after = jdbc.sql("select id, first_seen_at, status, title, extractor_version from job_posting where source = :s")
			.param("s", src)
			.query((rs, i) -> List.of(rs.getString(1), rs.getTimestamp(2), rs.getString(3), rs.getString(4),
					rs.getString(5)))
			.single();
		assertThat(after.get(0)).isEqualTo(before.get(0));
		assertThat((Timestamp) after.get(1)).isEqualTo((Timestamp) before.get(1));
		assertThat(after.subList(2, 5)).containsExactly("SHORTLISTED", "New title", "test-v2");
	}

	@Test
	void extractionWaitsForAStatusChangeWithoutDeadlock() throws Exception {
		assertNoRowIsHeldWhileWaiting(ok("Java contractor", 90.0), "DONE");
		assertNoRowIsHeldWhileWaiting(NOT_A_JOB, "SKIPPED");
	}

	/** A status change takes the linking lock, then updates rows: extraction must not hold one by then. */
	void assertNoRowIsHeldWhileWaiting(LlmExtractor.Outcome second, String expected) throws Exception {
		String src = source();
		store(src, "job", "<p>job</p>");
		Scripted e = new Scripted(d -> ok("Java contractor", 90.0));
		ExtractionService svc = service(e, true);
		svc.afterFetch("run_x", new SourceCounts(src), m -> {
		});
		e.version = "test-v2";
		e.fn = d -> second;
		svc.requeueOutdated(List.of(src));

		var extraction = tx.execute(s -> {
			postings.lock();
			var running = java.util.concurrent.CompletableFuture
				.runAsync(() -> svc.afterFetch("run_y", new SourceCounts(src), m -> {
				}));
			org.awaitility.Awaitility.await()
				.until(() -> jdbc.sql("select count(*) from pg_locks where locktype = 'advisory' and not granted")
					.query(Long.class)
					.single() > 0);
			jdbc.sql("set local lock_timeout = '2s'").update();
			jdbc.sql("update job_posting set status = 'SHORTLISTED' where source = :s").param("s", src).update();
			return running;
		});
		extraction.get(30, java.util.concurrent.TimeUnit.SECONDS);

		assertThat(state(src, "job")).isEqualTo(expected);
		assertThat(postingField(src, "status")).isEqualTo("SHORTLISTED");
	}

	@Test
	void temporaryLlmFailureLeavesTheDocumentQueued() {
		String src = source();
		store(src, "job", "<p>job</p>");
		Scripted e = new Scripted(d -> new LlmExtractor.Outcome(null, 1, "LLM call failed: HTTP 429", 0, 0, 0, true));
		SourceCounts counts = new SourceCounts(src);
		service(e, true).afterFetch("run_x", counts, m -> {
		});
		assertThat(counts.failed).isEqualTo(1);
		assertThat(state(src, "job")).isEqualTo("PENDING");
	}

	static final LlmExtractor.Outcome EXPIRED_KEY = new LlmExtractor.Outcome(null, 1,
			LlmFailure.of(LlmFailureTest.status(401)).message(), 0, 0, 0, true, true);

	@Test
	void expiredKeyStopsTheRunReportsOnceAndKeepsEverythingPending() {
		String a = source();
		String b = source();
		for (int i = 0; i < 6; i++) {
			store(a, "job" + i, "<p>job " + i + "</p>");
			store(b, "job" + i, "<p>job " + i + "</p>");
		}
		java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
		Scripted e = new Scripted(d -> {
			calls.incrementAndGet();
			return EXPIRED_KEY;
		});
		ExtractionService svc = service(e, true);
		SourceCounts countsA = new SourceCounts(a);

		List<String> problemsA = svc.afterFetch("run_key", countsA, m -> {
		});
		int callsAfterA = calls.get();
		List<String> problemsB = svc.afterFetch("run_key", new SourceCounts(b), m -> {
		});

		// The pool has 2 threads: at most the calls already started are made, then nothing more.
		assertThat(callsAfterA).isBetween(1, 2);
		assertThat(calls.get()).as("no call for the next source in the same run").isEqualTo(callsAfterA);
		assertThat(problemsA).singleElement()
			.asString()
			.startsWith("extraction stopped: OpenRouter rejected the API key")
			.contains("OPENROUTER_API_KEY", "6 documents stay PENDING");
		assertThat(problemsB).singleElement().asString().contains("OPENROUTER_API_KEY", "6 documents stay PENDING");
		assertThat(countsA.failed).isZero();
		for (int i = 0; i < 6; i++) {
			assertThat(state(a, "job" + i)).isEqualTo("PENDING");
			assertThat(state(b, "job" + i)).isEqualTo("PENDING");
		}
		List<String> errors = jdbc.sql("select error from raw_document where source = :s and error is not null")
			.param("s", a)
			.query(String.class)
			.list();
		assertThat(errors).isNotEmpty().allSatisfy(err -> assertThat(err).contains("API key").doesNotContain("temporary"));

		// After the fix (a new run): everything is extracted, nothing to re-extract.
		e.fn = d -> ok("Java contractor", 90.0);
		SourceCounts fixed = new SourceCounts(a);
		assertThat(svc.afterFetch("run_fixed", fixed, m -> {
		})).isEmpty();
		assertThat(fixed.extracted).isEqualTo(6);
		assertThat(state(a, "job0")).isEqualTo("DONE");
	}

	@Test
	void nativeLibraryErrorMarksTheDocumentFailed() {
		String src = source();
		store(src, "job", "<p>job</p>");
		Scripted e = new Scripted(d -> {
			throw new UnsatisfiedLinkError("no libtokenizers");
		});
		service(e, true).afterFetch("run_x", new SourceCounts(src), m -> {
		});
		assertThat(state(src, "job")).isEqualTo("FAILED");
	}

	@Test
	void unusableEmbeddingModelStopsBeforeAnyLlmCall() {
		String src = source();
		store(src, "job", "<p>job</p>");
		List<String> calls = new ArrayList<>();
		Scripted e = new Scripted(d -> {
			calls.add(d.sourceRef());
			return ok("x", null);
		});
		LocalEmbedder broken = new LocalEmbedder("/nonexistent") {
			@Override
			public float[] embed(String text) {
				throw new IllegalStateException("Could not load the embedding model");
			}
		};
		List<String> problems = service(e, true, broken, postings).afterFetch("run_x", new SourceCounts(src), m -> {
		});
		assertThat(calls).isEmpty();
		assertThat(problems).singleElement().asString().contains("embedding model unavailable");
		assertThat(state(src, "job")).isEqualTo("PENDING");
	}

	@Test
	void idCollisionIsRetriedInANewTransaction() {
		String src = source();
		store(src, "job", "<p>job</p>");
		java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
		PostingStore collidingOnce = new PostingStore(jdbc) {
			@Override
			public boolean upsert(long raw, String source, String ref, String url,
					dev.jobhuntr.store.NormalisedPosting p, float[] emb, String v, Instant first, Instant last) {
				if (calls.incrementAndGet() == 1) {
					// What a real PK collision does: the failed statement aborts the transaction, then the
					// driver error surfaces as DuplicateKeyException.
					try {
						jdbc.sql("select 1 / 0").query(Integer.class).single();
					}
					catch (RuntimeException ignored) {
						// transaction is now aborted
					}
					throw new org.springframework.dao.DuplicateKeyException("job_posting_pkey");
				}
				return super.upsert(raw, source, ref, url, p, emb, v, first, last);
			}
		};
		SourceCounts counts = new SourceCounts(src);
		service(new Scripted(d -> ok("Java", null)), true, embedder, collidingOnce).afterFetch("run_x", counts, m -> {
		});
		assertThat(calls.get()).isEqualTo(2);
		assertThat(counts.newJobs).isEqualTo(1);
		assertThat(state(src, "job")).isEqualTo("DONE");
	}

	@Test
	void seenTimesComeFromTheRawDocumentAndReextractionDoesNotRefreshThem() {
		String src = source();
		Instant fetched = Instant.parse("2026-10-01T00:00:00Z");
		raw.save(RawDocument.of(src, "job", null, fetched, "text/html", "<p>job</p>"), fetched);
		Scripted e = new Scripted(d -> ok("Java", null));
		ExtractionService svc = service(e, true);
		svc.afterFetch("run_x", new SourceCounts(src), m -> {
		});
		assertThat(postingField(src, "first_seen_at")).startsWith("2026-10-01");
		assertThat(postingField(src, "last_seen_at")).startsWith("2026-10-01");
		e.version = "test-v9";
		svc.requeueOutdated(List.of(src));
		svc.afterFetch("run_y", new SourceCounts(src), m -> {
		});
		assertThat(postingField(src, "last_seen_at")).startsWith("2026-10-01");
	}

	@Test
	void postingWhoseDocumentStopsBeingAJobIsFlaggedNotDeleted() {
		String src = source();
		store(src, "job", "<p>job</p>");
		Scripted e = new Scripted(d -> ok("Java", null));
		ExtractionService svc = service(e, true);
		svc.afterFetch("run_x", new SourceCounts(src), m -> {
		});
		e.version = "test-v2";
		e.fn = d -> NOT_A_JOB;
		svc.requeueOutdated(List.of(src));
		svc.afterFetch("run_y", new SourceCounts(src), m -> {
		});
		assertThat(state(src, "job")).isEqualTo("SKIPPED");
		assertThat(postingField(src, "extraction_warnings")).contains("NOT_A_JOB");
		assertThat(postingField(src, "status")).isEqualTo("NEW");
	}

	@Test
	void requeueOnlyTouchesTheGivenSources() {
		String a = source();
		String b = source();
		store(a, "job", "<p>a</p>");
		store(b, "job", "<p>b</p>");
		Scripted e = new Scripted(d -> ok("Java", null));
		ExtractionService svc = service(e, true);
		svc.afterFetch("r", new SourceCounts(a), m -> {
		});
		svc.afterFetch("r", new SourceCounts(b), m -> {
		});
		e.version = "test-v3";
		assertThat(svc.requeueOutdated(List.of(a))).isEqualTo(1);
		assertThat(state(b, "job")).isEqualTo("DONE");
	}

	@Test
	void unknownEngagementRecordsAWarning() {
		ExtractedPosting x = new ExtractedPosting(true, "Dev", null, null, null, null, null, null, null, null, null,
				null, null, null, null, null, null);
		var n = service(new Scripted(d -> null), true).normalise(x,
				RawDocument.of("s", "r", null, Instant.now(), "text/html", "<p>x</p>"));
		assertThat(n.engagement()).isEqualTo("UNKNOWN");
		assertThat(n.workMode()).isEqualTo("UNKNOWN");
		assertThat(n.remoteScope()).isEqualTo("UNCLEAR");
		assertThat(n.rateConfidence()).isEqualTo("NONE");
		assertThat(n.warnings()).contains("engagement not stated");
	}

}
