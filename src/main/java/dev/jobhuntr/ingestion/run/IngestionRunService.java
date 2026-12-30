package dev.jobhuntr.ingestion.run;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import dev.jobhuntr.ingestion.Discovery;
import dev.jobhuntr.ingestion.ListingRef;
import dev.jobhuntr.ingestion.RawDocument;
import dev.jobhuntr.ingestion.RawDocumentStore;
import dev.jobhuntr.ingestion.SourceConnector;
import dev.jobhuntr.ingestion.SourceRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * Runs ingestion (source-ingestion spec, design D11): one run at a time on a single thread; a request
 * while one is running attaches to it. Each source is isolated, so one failing (including failing to
 * save its counts) doesn't stop the others. Progress goes to listeners passed to {@link #start}, which
 * are registered before the run can publish anything. Runs never depend on a client being connected.
 */
@Service
public class IngestionRunService {

	private static final Logger log = LoggerFactory.getLogger(IngestionRunService.class);

	/** Most problems kept per source; the rest are counted ("+N more"). */
	static final int MAX_ERRORS = 5;

	private final SourceRegistry registry;

	private final RawDocumentStore store;

	private final RunRepository runs;

	private final ObjectProvider<RunStep> steps;

	private final Clock clock;

	/** Runs started before this instant belong to a previous process (see failInterruptedRuns). */
	private final Instant bootTime;

	private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "ingestion-run");
		t.setDaemon(true);
		return t;
	});

	private ActiveRun active;

	public IngestionRunService(SourceRegistry registry, RawDocumentStore store, RunRepository runs,
			ObjectProvider<RunStep> steps, Clock clock) {
		this.registry = registry;
		this.store = store;
		this.runs = runs;
		this.steps = steps;
		this.clock = clock;
		this.bootTime = clock.instant();
	}

	/**
	 * A started (or attached-to) run. {@code completion} yields the final summary; closing
	 * {@code subscription} stops progress delivery to the listener passed to start.
	 */
	public record RunStart(String runId, boolean alreadyRunning, CompletableFuture<RunSummary> completion,
			AutoCloseable subscription) {
	}

	/** The latest progress event of the run in progress, and when it was published (get-run-live-progress). */
	public record LiveProgress(String source, String message, int done, int total, Instant updatedAt) {
	}

	private static final class ActiveRun {

		final String runId;

		volatile LiveProgress latest;

		final CompletableFuture<RunSummary> completion = new CompletableFuture<>();

		final List<Consumer<RunProgress>> listeners = new CopyOnWriteArrayList<>();

		boolean closed; // guarded by the service monitor

		ActiveRun(String runId) {
			this.runId = runId;
		}

	}

	public RunStart start(Trigger trigger, List<String> sourceIds) {
		return start(trigger, sourceIds, null);
	}

	/**
	 * Starts a run over the given sources (all enabled when empty), or attaches to the run in progress.
	 * {@code listener} (optional) receives that run's progress from its first event.
	 *
	 * @throws IllegalArgumentException naming unknown source ids and the valid ones
	 */
	public synchronized RunStart start(Trigger trigger, List<String> sourceIds, Consumer<RunProgress> listener) {
		List<SourceConnector> selected = select(sourceIds);
		boolean attach = active != null && !active.closed;
		ActiveRun run = attach ? active : new ActiveRun(runs.create(trigger, clock.instant()));
		AutoCloseable subscription = () -> {
		};
		if (listener != null) {
			run.listeners.add(listener);
			subscription = () -> run.listeners.remove(listener);
		}
		if (!attach) {
			active = run;
			executor.execute(() -> execute(run, selected));
		}
		return new RunStart(run.runId, attach, run.completion, subscription);
	}

	/**
	 * The latest progress of run {@code runId} if this process is executing it and it has published
	 * anything; empty for finished runs, other ids and runs from before a restart.
	 */
	public Optional<LiveProgress> progress(String runId) {
		ActiveRun run;
		synchronized (this) {
			run = active;
			if (run == null || run.closed || !run.runId.equals(runId)) {
				return Optional.empty();
			}
		}
		return Optional.ofNullable(run.latest);
	}

	public List<String> unknownSources(List<String> ids) {
		return ids == null ? List.of() : ids.stream().filter(id -> registry.find(id).isEmpty()).toList();
	}

	private List<SourceConnector> select(List<String> ids) {
		if (ids == null || ids.isEmpty()) {
			return registry.all();
		}
		List<String> unknown = unknownSources(ids);
		if (!unknown.isEmpty()) {
			throw new IllegalArgumentException(
					"Unknown source(s) " + unknown + ". Valid source ids: " + registry.ids());
		}
		return ids.stream().distinct().map(id -> registry.find(id).orElseThrow()).toList();
	}

	private void execute(ActiveRun run, List<SourceConnector> sources) {
		RunStatus status = RunStatus.DONE;
		try {
			int failedSources = 0;
			for (int i = 0; i < sources.size(); i++) {
				SourceCounts counts = runSource(run, sources.get(i), i, sources.size());
				try {
					runs.saveSource(run.runId, counts.snapshot());
				}
				catch (RuntimeException e) {
					log.error("Could not save counts for source {} in run {}", counts.source, run.runId, e);
				}
				if (RunStep.fetchFailed(counts.error) && counts.fetched == 0) {
					failedSources++;
				}
			}
			if (!sources.isEmpty() && failedSources == sources.size()) {
				status = RunStatus.FAILED;
			}
		}
		catch (RuntimeException e) {
			log.error("Ingestion run {} failed", run.runId, e);
			status = RunStatus.FAILED;
		}
		finally {
			RunSummary summary = null;
			RuntimeException failure = null;
			for (int attempt = 1; attempt <= 2 && summary == null; attempt++) {
				try {
					runs.finish(run.runId, status, clock.instant());
					summary = runs.find(run.runId).orElseThrow();
				}
				catch (RuntimeException e) {
					failure = e;
					log.error("Could not finish run {} (attempt {}); it is marked FAILED at next startup if left RUNNING",
							run.runId, attempt, e);
				}
			}
			synchronized (this) {
				run.closed = true;
			}
			run.listeners.clear();
			if (summary != null) {
				run.completion.complete(summary);
			}
			else {
				run.completion.completeExceptionally(failure);
			}
		}
	}

	private SourceCounts runSource(ActiveRun run, SourceConnector source, int index, int total) {
		SourceCounts counts = new SourceCounts(source.id());
		Consumer<String> progress = msg -> publish(run, new RunProgress(run.runId, source.id(), msg, index, total));
		List<String> problems = new ArrayList<>();
		int moreProblems = 0;
		try {
			progress.accept(source.id() + ": discovering");
			Instant since = runs.lastSuccess(source.id()).orElse(null);
			Discovery d = source.discover(since);
			if (d.skipped() != null) {
				progress.accept(source.id() + ": skipped: " + d.skipped());
				// Documents already queued (e.g. for re-extraction) are still processed. A failure here
				// doesn't turn the skip into a source failure.
				try {
					for (RunStep step : steps.orderedStream().toList()) {
						for (String p : step.afterFetch(run.runId, counts, progress)) {
							moreProblems += add(problems, p);
						}
					}
				}
				catch (RuntimeException e) {
					log.warn("Post-fetch step failed for skipped source {} in run {}", source.id(), run.runId, e);
					moreProblems += add(problems, e.getClass().getSimpleName() + ": " + e.getMessage());
				}
				counts.error = "skipped: " + d.skipped() + (problems.isEmpty() ? "" : "; " + String.join("; ", problems))
						+ (moreProblems > 0 ? "; (+" + moreProblems + " more)" : "");
				return counts;
			}
			for (String e : d.errors()) {
				moreProblems += add(problems, e);
			}
			int n = d.refs().size();
			for (int i = 0; i < n; i++) {
				ListingRef ref = d.refs().get(i);
				try {
					Instant now = clock.instant();
					boolean known = ref.body() == null && ref.hashInput() != null && store.seenUnchanged(source.id(),
							ref.sourceRef(), RawDocument.sha256(ref.hashInput()), ref.postedAt(), now);
					boolean unchanged = known
							|| store.save(source.fetch(ref, now), now) == RawDocumentStore.Result.UNCHANGED;
					counts.fetched++;
					if (unchanged) {
						counts.unchanged++;
					}
				}
				catch (RuntimeException e) {
					counts.failed++;
					moreProblems += add(problems, "ref " + ref.sourceRef() + ": " + e.getMessage());
				}
				if ((i + 1) % 25 == 0 || i + 1 == n) {
					progress.accept(source.id() + ": " + (i + 1) + "/" + n + " fetched");
				}
			}
			for (RunStep step : steps.orderedStream().toList()) {
				for (String p : step.afterFetch(run.runId, counts, progress)) {
					moreProblems += add(problems, p);
				}
			}
		}
		catch (RuntimeException e) {
			log.warn("Source {} failed in run {}", source.id(), run.runId, e);
			moreProblems += add(problems, e.getClass().getSimpleName() + ": " + e.getMessage());
		}
		if (!problems.isEmpty()) {
			counts.error = String.join("; ", problems) + (moreProblems > 0 ? "; (+" + moreProblems + " more)" : "");
		}
		return counts;
	}

	/** Adds a problem if under the cap; returns 1 if it was dropped instead. */
	private static int add(List<String> problems, String problem) {
		if (problems.size() < MAX_ERRORS) {
			problems.add(problem);
			return 0;
		}
		return 1;
	}

	private void publish(ActiveRun run, RunProgress p) {
		run.latest = new LiveProgress(p.source(), p.message(), p.done(), p.total(), clock.instant());
		for (Consumer<RunProgress> l : run.listeners) {
			try {
				l.accept(p);
			}
			catch (RuntimeException e) {
				log.debug("Progress listener failed", e);
			}
		}
	}

	/** Runs left RUNNING by a previous process can never finish. Only runs started before boot are touched. */
	@EventListener(ApplicationReadyEvent.class)
	void failInterruptedRuns() {
		int n = runs.failInterrupted(bootTime, clock.instant());
		if (n > 0) {
			log.warn("Marked {} ingestion run(s) left RUNNING by a previous shutdown as FAILED", n);
		}
	}

}
