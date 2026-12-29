package dev.jobhuntr.ingestion.run;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import dev.jobhuntr.TestcontainersConfiguration;
import dev.jobhuntr.ingestion.Discovery;
import dev.jobhuntr.ingestion.ListingRef;
import dev.jobhuntr.ingestion.RawDocumentStore;
import dev.jobhuntr.ingestion.SourceConnector;
import dev.jobhuntr.ingestion.SourceRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** "Ingestion runs" scenarios, with fake connectors against a real database. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(TestcontainersConfiguration.class)
class IngestionRunServiceTest {

	@Autowired
	RawDocumentStore store;

	@Autowired
	RunRepository runs;

	/** No extraction step: these tests are about fetching and run bookkeeping. */
	final ObjectProvider<RunStep> steps = new org.springframework.beans.factory.support.StaticListableBeanFactory()
		.getBeanProvider(RunStep.class);

	@Autowired
	JdbcClient jdbc;

	IngestionRunService service(SourceConnector... connectors) {
		return new IngestionRunService(new SourceRegistry(List.of(connectors)), store, runs, steps, Clock.systemUTC());
	}

	@Test
	void oneSourceFailingDoesNotStopTheOthers() throws Exception {
		String ok = unique("ok");
		String bad = unique("bad");
		RunSummary s = service(fixed(ok, 3), failing(bad)).start(Trigger.MANUAL, List.of())
			.completion()
			.get(30, TimeUnit.SECONDS);

		assertThat(s.status()).isEqualTo(RunStatus.DONE);
		assertThat(s.finishedAt()).isNotNull();
		assertThat(s.perSource()).extracting(SourceSummary::source).containsExactlyInAnyOrder(ok, bad);
		SourceSummary okRow = row(s, ok);
		assertThat(okRow.fetched()).isEqualTo(3);
		assertThat(okRow.error()).isNull();
		assertThat(row(s, bad).error()).contains("boom");
	}

	@Test
	void secondRunCountsUnchangedDocuments() throws Exception {
		String src = unique("again");
		IngestionRunService svc = service(fixed(src, 2));
		svc.start(Trigger.MANUAL, List.of()).completion().get(30, TimeUnit.SECONDS);
		RunSummary second = svc.start(Trigger.SCHEDULED, List.of()).completion().get(30, TimeUnit.SECONDS);
		assertThat(second.trigger()).isEqualTo(Trigger.SCHEDULED);
		assertThat(row(second, src).unchanged()).isEqualTo(2);
	}

	@Test
	void listingKnownToBeUnchangedIsNotFetchedAgain() throws Exception {
		String src = unique("lazy");
		List<String> hashes = new CopyOnWriteArrayList<>(List.of("a1", "b1"));
		List<String> fetched = new CopyOnWriteArrayList<>();
		IngestionRunService svc = service(new SourceConnector() {
			public String id() {
				return src;
			}

			public Discovery discover(Instant since) {
				return Discovery.of(List.of(new ListingRef("a", null, "text/html", null, hashes.get(0)),
						new ListingRef("b", null, "text/html", null, hashes.get(1))));
			}

			public dev.jobhuntr.ingestion.RawDocument fetch(ListingRef ref, Instant now) {
				fetched.add(ref.sourceRef());
				if (fetched.size() == 2) {
					throw new IllegalStateException("HTTP 503"); // b fails on the first run
				}
				return new dev.jobhuntr.ingestion.RawDocument(src, ref.sourceRef(), null, now, "text/html", "body",
						dev.jobhuntr.ingestion.RawDocument.sha256(ref.hashInput()));
			}
		});
		RunSummary first = svc.start(Trigger.MANUAL, List.of()).completion().get(30, TimeUnit.SECONDS);
		assertThat(row(first, src).failed()).isEqualTo(1);
		Instant seen = lastSeen(src);

		RunSummary second = svc.start(Trigger.MANUAL, List.of()).completion().get(30, TimeUnit.SECONDS);
		assertThat(fetched).containsExactly("a", "b", "b"); // a is known; b failed, so it is tried again
		assertThat(row(second, src).fetched()).isEqualTo(2);
		assertThat(row(second, src).unchanged()).isEqualTo(1);
		assertThat(lastSeen(src)).isAfter(seen);

		hashes.set(0, "a2");
		svc.start(Trigger.MANUAL, List.of()).completion().get(30, TimeUnit.SECONDS);
		assertThat(fetched).containsExactly("a", "b", "b", "a");
	}

	private Instant lastSeen(String src) {
		return jdbc.sql("select last_seen_at from raw_document where source = :s and source_ref = 'a'")
			.param("s", src)
			.query(java.sql.Timestamp.class)
			.single()
			.toInstant();
	}

	@Test
	void requestWhileRunningAttachesToTheRunInProgress() throws Exception {
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		String src = unique("slow");
		IngestionRunService svc = service(new SourceConnector() {
			public String id() {
				return src;
			}

			public Discovery discover(Instant since) {
				entered.countDown();
				try {
					release.await(30, TimeUnit.SECONDS);
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				return Discovery.of(List.of());
			}
		});
		IngestionRunService.RunStart first = svc.start(Trigger.MANUAL, List.of());
		assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
		IngestionRunService.RunStart second = svc.start(Trigger.MANUAL, List.of());

		assertThat(first.alreadyRunning()).isFalse();
		assertThat(second.alreadyRunning()).isTrue();
		assertThat(second.runId()).isEqualTo(first.runId());
		release.countDown();
		assertThat(first.completion().get(30, TimeUnit.SECONDS).status()).isEqualTo(RunStatus.DONE);
	}

	@Test
	void progressShowsTheLatestEventOfTheRunInProgressOnly() throws Exception {
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		String src = unique("live");
		IngestionRunService svc = service(new SourceConnector() {
			public String id() {
				return src;
			}

			public Discovery discover(Instant since) {
				entered.countDown();
				try {
					release.await(30, TimeUnit.SECONDS);
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				return Discovery.of(List.of());
			}
		});
		assertThat(svc.progress("run_0")).isEmpty();
		IngestionRunService.RunStart run = svc.start(Trigger.MANUAL, List.of());
		assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

		IngestionRunService.LiveProgress p = svc.progress(run.runId()).orElseThrow();
		assertThat(p.source()).isEqualTo(src);
		assertThat(p.message()).isEqualTo(src + ": discovering");
		assertThat(p.done()).isZero();
		assertThat(p.total()).isEqualTo(1);
		assertThat(p.updatedAt()).isNotNull();
		assertThat(svc.progress("run_0")).isEmpty(); // other ids

		release.countDown();
		run.completion().get(30, TimeUnit.SECONDS);
		assertThat(svc.progress(run.runId())).isEmpty(); // finished
	}

	@Test
	void runOnlyTheRequestedSources() throws Exception {
		String a = unique("a");
		String b = unique("b");
		RunSummary s = service(fixed(a, 1), fixed(b, 1)).start(Trigger.MANUAL, List.of(b))
			.completion()
			.get(30, TimeUnit.SECONDS);
		assertThat(s.perSource()).extracting(SourceSummary::source).containsExactly(b);
	}

	@Test
	void unknownSourceIsRejectedListingValidIds() {
		String a = unique("valid");
		assertThatThrownBy(() -> service(fixed(a, 1)).start(Trigger.MANUAL, List.of("monster")))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("monster")
			.hasMessageContaining(a);
	}

	@Test
	void allSourcesFailingFailsTheRun() throws Exception {
		RunSummary s = service(failing(unique("x")), failing(unique("y"))).start(Trigger.MANUAL, List.of())
			.completion()
			.get(30, TimeUnit.SECONDS);
		assertThat(s.status()).isEqualTo(RunStatus.FAILED);
	}

	@Test
	void listenerPassedToStartReceivesProgressFromTheFirstEvent() throws Exception {
		String src = unique("prog");
		List<RunProgress> events = new CopyOnWriteArrayList<>();
		IngestionRunService.RunStart start = service(fixed(src, 2)).start(Trigger.MANUAL, List.of(), events::add);
		start.completion().get(30, TimeUnit.SECONDS);
		assertThat(events).extracting(RunProgress::message).first().isEqualTo(src + ": discovering");
		assertThat(events).extracting(RunProgress::message).anyMatch(m -> m.contains("2/2 fetched"));
	}

	@Test
	void discoveryErrorsAreCapped() throws Exception {
		String src = unique("noisy");
		SourceConnector noisy = new SourceConnector() {
			public String id() {
				return src;
			}

			public Discovery discover(Instant since) {
				return Discovery.of(List.of(), java.util.stream.IntStream.range(0, 500).mapToObj(i -> "item " + i).toList());
			}
		};
		RunSummary s = service(noisy).start(Trigger.MANUAL, List.of()).completion().get(30, TimeUnit.SECONDS);
		assertThat(row(s, src).error()).contains("item 4").doesNotContain("item 5;").endsWith("(+495 more)");
	}

	@Test
	void failingToSaveOneSourcesCountsDoesNotStopTheOthers() throws Exception {
		String a = unique("unsaved");
		String b = unique("saved");
		RunRepository flaky = new RunRepository(jdbc) {
			@Override
			public void saveSource(String runId, SourceSummary s) {
				if (s.source().equals(a)) {
					throw new IllegalStateException("db down");
				}
				super.saveSource(runId, s);
			}
		};
		RunSummary s = new IngestionRunService(new SourceRegistry(List.of(fixed(a, 1), fixed(b, 1))), store, flaky, steps,
				Clock.systemUTC())
			.start(Trigger.MANUAL, List.of())
			.completion()
			.get(30, TimeUnit.SECONDS);
		assertThat(s.perSource()).extracting(SourceSummary::source).containsExactly(b);
		assertThat(s.status()).isEqualTo(RunStatus.DONE);
	}

	@Test
	void stepFailureOnASkippedSourceKeepsItSkipped() throws Exception {
		String src = unique("skip");
		SourceConnector skipping = new SourceConnector() {
			public String id() {
				return src;
			}

			public Discovery discover(Instant since) {
				return Discovery.skipped("min interval");
			}
		};
		var factory = new org.springframework.beans.factory.support.StaticListableBeanFactory();
		factory.addBean("failingStep", (RunStep) (runId, counts, progress) -> {
			throw new IllegalStateException("db blip");
		});
		RunSummary s = new IngestionRunService(new SourceRegistry(List.of(skipping)), store, runs,
				factory.getBeanProvider(RunStep.class), Clock.systemUTC())
			.start(Trigger.MANUAL, List.of())
			.completion()
			.get(30, TimeUnit.SECONDS);
		assertThat(s.status()).isEqualTo(RunStatus.DONE);
		assertThat(row(s, src).error()).startsWith("skipped: min interval").contains("db blip");
	}

	@Test
	void stoppedExtractionIsShownButIsNotAFailedFetch() throws Exception {
		// Nothing new to fetch, and extraction stopped on a bad key: the fetch itself worked.
		String src = unique("stopped");
		var factory = new org.springframework.beans.factory.support.StaticListableBeanFactory();
		factory.addBean("stoppingStep", (RunStep) (runId, counts, progress) -> List
			.of(RunStep.NOT_A_FETCH_PROBLEM + " OpenRouter rejected the API key. 3 documents stay PENDING."));
		RunSummary s = new IngestionRunService(new SourceRegistry(List.of(fixed(src, 0))), store, runs,
				factory.getBeanProvider(RunStep.class), Clock.systemUTC())
			.start(Trigger.MANUAL, List.of())
			.completion()
			.get(30, TimeUnit.SECONDS);

		assertThat(s.status()).isEqualTo(RunStatus.DONE);
		assertThat(row(s, src).error()).startsWith("extraction stopped:").contains("API key");
		assertThat(runs.lastSuccess(src)).as("the fetch counts as a success").isPresent();
	}

	@Test
	void onlyRunsStartedBeforeBootAreMarkedFailed() {
		Instant boot = Instant.now();
		String old = runs.create(Trigger.MANUAL, boot.minusSeconds(60));
		String current = runs.create(Trigger.SCHEDULED, boot.plusSeconds(1));
		assertThat(runs.failInterrupted(boot, Instant.now())).isGreaterThanOrEqualTo(1);
		assertThat(runs.find(old).orElseThrow().status()).isEqualTo(RunStatus.FAILED);
		assertThat(runs.find(current).orElseThrow().status()).isEqualTo(RunStatus.RUNNING);
		runs.finish(current, RunStatus.DONE, Instant.now());
	}

	private static SourceSummary row(RunSummary s, String source) {
		return s.perSource().stream().filter(r -> r.source().equals(source)).findFirst().orElseThrow();
	}

	private static String unique(String p) {
		return p + "-" + System.nanoTime();
	}

	private static SourceConnector fixed(String id, int n) {
		return new SourceConnector() {
			public String id() {
				return id;
			}

			public Discovery discover(Instant since) {
				return Discovery.of(java.util.stream.IntStream.range(0, n)
					.mapToObj(i -> new ListingRef("r" + i, "https://example.test/" + i, "text/html", "<p>" + i + "</p>", null))
					.toList());
			}
		};
	}

	private static SourceConnector failing(String id) {
		return new SourceConnector() {
			public String id() {
				return id;
			}

			public Discovery discover(Instant since) {
				throw new IllegalStateException("boom");
			}
		};
	}

}
