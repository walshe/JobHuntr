package dev.jobhuntr.mcp;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.jobhuntr.ingestion.SourceRegistry;
import dev.jobhuntr.ingestion.run.IngestionRunService;
import dev.jobhuntr.ingestion.run.IngestionRunService.LiveProgress;
import dev.jobhuntr.ingestion.run.IngestionRunService.RunStart;
import dev.jobhuntr.ingestion.run.RunProgress;
import dev.jobhuntr.ingestion.run.RunRepository;
import dev.jobhuntr.ingestion.run.RunStatus;
import dev.jobhuntr.ingestion.run.RunSummary;
import dev.jobhuntr.ingestion.run.SourceSummary;
import dev.jobhuntr.ingestion.run.Trigger;
import dev.jobhuntr.mcp.ToolGroup.Group;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.annotation.McpProgressToken;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.ai.mcp.annotation.context.McpSyncRequestContext;
import org.springframework.stereotype.Component;

/** Ingestion tools: refresh_sources (trigger) and get_run (read). Design D11. */
@Component
public class RunTools {

	private static final Logger log = LoggerFactory.getLogger(RunTools.class);

	static final int DEFAULT_WAIT_SECONDS = 300;

	static final int MAX_WAIT_SECONDS = 600;

	private static final Pattern RUN_ID = Pattern.compile("^run_\\d+$");

	/** get_run's result: the stored run plus, while it runs here, its latest progress. */
	public record Run(String runId, String trigger, String status, Instant startedAt, Instant finishedAt,
			List<SourceSummary> perSource, @JsonInclude(JsonInclude.Include.NON_NULL) LiveProgress progress) {

		static Run of(RunSummary s, LiveProgress progress) {
			return new Run(s.runId(), s.trigger().name(), s.status().name(), s.startedAt(), s.finishedAt(),
					s.perSource(), progress);
		}

	}

	/** refresh_sources' result: the get_run shape (when waited on) plus already_running. */
	public record Refresh(String runId, String trigger, String status, Instant startedAt, Instant finishedAt,
			List<SourceSummary> perSource, @JsonInclude(JsonInclude.Include.NON_NULL) LiveProgress progress,
			boolean alreadyRunning, @JsonInclude(JsonInclude.Include.NON_NULL) String message) {

		static Refresh of(Run r, boolean alreadyRunning, String message) {
			return new Refresh(r.runId(), r.trigger(), r.status(), r.startedAt(), r.finishedAt(), r.perSource(),
					r.progress(), alreadyRunning, message);
		}

	}

	/** Without waiting: just enough to poll get_run. */
	public record Started(String runId, String status, boolean alreadyRunning) {
	}

	private final IngestionRunService service;

	private final RunRepository runs;

	private final SourceRegistry registry;

	public RunTools(IngestionRunService service, RunRepository runs, SourceRegistry registry) {
		this.service = service;
		this.runs = runs;
		this.registry = registry;
	}

	@ToolGroup(Group.TRIGGER)
	@McpTool(name = "refresh_sources", title = "Refresh sources", description = """
			Fetch new postings from the job sources and extract them into the store (an ingestion run). \
			Runs also happen on a schedule, so only call this when the user asks for fresh data. Only one \
			run happens at a time: if one is already running, this attaches to it (already_running=true) \
			instead of starting another.
			wait=false (default) returns {run_id, status: RUNNING, already_running} at once; poll get_run \
			for the outcome. wait=true keeps the call open until the run ends (or wait_timeout_seconds \
			passes), sends progress notifications while waiting, and returns the run summary in get_run's \
			shape; on timeout it returns status RUNNING with the run's latest progress, and the run carries \
			on in the background.""",
			annotations = @McpAnnotations(readOnlyHint = false, idempotentHint = false, destructiveHint = false,
					openWorldHint = true))
	public CallToolResult refreshSources(McpSyncRequestContext ctx, @McpProgressToken Object progressToken,
			@McpToolParam(required = false, description = """
					Source ids to run, e.g. ["remotive", "hn"]. Default: all enabled sources (listed in the \
					sources://status resource). Ignored when attaching to a run already in progress.""") List<String> sources,
			@McpToolParam(required = false, description = "Wait for the run to finish. Default false.") Boolean wait,
			@McpToolParam(required = false, description = """
					With wait=true, the longest to wait, 1–600 seconds. Default 300.""") Integer wait_timeout_seconds) {
		return ToolResults.run("refresh_sources", () -> {
			List<String> unknown = service.unknownSources(sources);
			if (!unknown.isEmpty()) {
				throw new ToolInputException("Unknown source id(s) " + unknown + ". Valid source ids: "
						+ registry.ids() + " (omit sources to run them all).");
			}
			int timeout = wait_timeout_seconds == null ? DEFAULT_WAIT_SECONDS : wait_timeout_seconds;
			if (timeout < 1 || timeout > MAX_WAIT_SECONDS) {
				throw new ToolInputException("wait_timeout_seconds " + timeout + " is out of range; use 1–"
						+ MAX_WAIT_SECONDS + " (default " + DEFAULT_WAIT_SECONDS + ").");
			}
			if (!Boolean.TRUE.equals(wait)) {
				RunStart start = service.start(Trigger.MANUAL, sources);
				return new Started(start.runId(), "RUNNING", start.alreadyRunning());
			}
			return waitFor(ctx, progressToken, sources, timeout);
		});
	}

	private Object waitFor(McpSyncRequestContext ctx, Object progressToken, List<String> sources, int timeout) {
		ProgressQueue queue = hasToken(progressToken) ? new ProgressQueue() : null;
		RunStart start = service.start(Trigger.MANUAL, sources, queue);
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeout);
		int sent = 0;
		try {
			while (true) {
				long left = deadline - System.nanoTime();
				if (start.completion().isDone() || left <= 0) {
					sent = forward(queue, ctx, sent); // events published before the end, still within the call
					if (start.completion().isDone()) {
						return Refresh.of(Run.of(start.completion().get(), null), start.alreadyRunning(), null);
					}
					return Refresh.of(view(runs.find(start.runId()).orElseThrow()), start.alreadyRunning(),
							"Still running after " + timeout
							+ "s; it continues in the background. Poll get_run with run_id " + start.runId() + ".");
				}
				long slice = Math.min(left, POLL.toNanos());
				if (queue == null) {
					try {
						start.completion().get(slice, TimeUnit.NANOSECONDS);
					}
					catch (TimeoutException e) {
						// loop: re-check the deadline
					}
				}
				else {
					RunProgress p = queue.events.poll(slice, TimeUnit.NANOSECONDS);
					if (p != null) {
						sent = send(ctx, p, sent);
						sent = forward(queue, ctx, sent);
					}
				}
			}
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("interrupted while waiting for " + start.runId(), e);
		}
		catch (ExecutionException e) {
			throw new IllegalStateException("run " + start.runId() + " could not be finished: "
					+ e.getCause().getMessage(), e.getCause());
		}
		finally {
			try {
				start.subscription().close();
			}
			catch (Exception e) {
				log.debug("Closing progress subscription failed", e);
			}
		}
	}

	private static final java.time.Duration POLL = java.time.Duration.ofMillis(200);

	private static boolean hasToken(Object token) {
		return token != null && !(token instanceof String s && s.isBlank());
	}

	/** Sends everything queued so far, on the calling (request) thread. */
	private static int forward(ProgressQueue queue, McpSyncRequestContext ctx, int sent) {
		if (queue == null) {
			return sent;
		}
		RunProgress p;
		while ((p = queue.events.poll()) != null) {
			sent = send(ctx, p, sent);
		}
		return sent;
	}

	/** The counter keeps progress strictly increasing, as MCP requires; the message carries the detail. */
	private static int send(McpSyncRequestContext ctx, RunProgress p, int sent) {
		int n = sent + 1;
		ctx.progress(spec -> spec.progress(n).message(p.message()));
		return n;
	}

	/**
	 * Hands run progress from the ingestion thread to the waiting request thread. The ingestion thread
	 * only offers to a bounded queue and never blocks: sending to the client (which can stall) happens on
	 * the request thread, so a slow client can delay only its own call, never the run. When the queue is
	 * full, events are dropped; they are informational. Notifications go out only while the call is
	 * open, because only the waiting call sends them.
	 */
	static final class ProgressQueue implements Consumer<RunProgress> {

		static final int CAPACITY = 256;

		final BlockingQueue<RunProgress> events = new ArrayBlockingQueue<>(CAPACITY);

		@Override
		public void accept(RunProgress p) {
			events.offer(p);
		}

	}

	@ToolGroup(Group.READ)
	@McpTool(name = "get_run", title = "Get run", description = """
			Get an ingestion run by id (run_ plus a number, from refresh_sources): its trigger (MANUAL or \
			SCHEDULED), status (RUNNING, DONE or FAILED), start and finish times, and per-source counts \
			{source, fetched, unchanged, extracted, new_jobs, failed, error} for each source that has \
			finished. While RUNNING it also has progress {source, message, done, total, updated_at}: the \
			step in progress (e.g. "hn: 120/456 fetched"), the source's position in the run and when that \
			step was reported; report it when the user asks how a run is going. new_jobs counts postings \
			stored for the first time; find them with search_jobs status [NEW] or first_seen_after.""",
			annotations = @McpAnnotations(readOnlyHint = true, idempotentHint = true, destructiveHint = false,
					openWorldHint = false))
	public CallToolResult getRun(@McpToolParam(description = "Run id, e.g. run_12.") String run_id) {
		return ToolResults.run("get_run", () -> {
			String id = run_id == null ? "" : run_id.strip();
			if (!RUN_ID.matcher(id).matches()) {
				throw new ToolInputException("run_id '" + run_id
						+ "' is not a run id; run ids look like run_12 and come from refresh_sources.");
			}
			RunSummary s = runs.find(id)
				.orElseThrow(() -> new ToolInputException("Run " + id
						+ " was not found. Start one with refresh_sources, or see sources://status for recent runs."));
			return view(s);
		});
	}

	/** Live progress only for a stored RUNNING run, so a run that just finished never shows stale progress. */
	private Run view(RunSummary s) {
		LiveProgress p = s.status() == RunStatus.RUNNING ? service.progress(s.runId()).orElse(null) : null;
		return Run.of(s, p);
	}

}
