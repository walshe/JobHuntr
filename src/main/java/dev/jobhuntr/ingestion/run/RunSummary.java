package dev.jobhuntr.ingestion.run;

import java.time.Instant;
import java.util.List;

/** The shape get_run returns (mcp-surface spec). */
public record RunSummary(String runId, Trigger trigger, RunStatus status, Instant startedAt, Instant finishedAt,
		List<SourceSummary> perSource) {
}
