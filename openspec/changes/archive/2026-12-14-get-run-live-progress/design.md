## Context

`IngestionRunService` runs one ingestion run at a time on a single background thread (`ActiveRun`).
While it runs it publishes `RunProgress(runId, source, message, done, total)` to listeners. Only a
waiting `refresh_sources` call subscribes. `get_run` reads from the database (`RunRepository.find`),
where `ingestion_run_source` rows are written only when each source finishes. So a polling caller
sees nothing until the first source is done. On a first fill, HN alone took about 9 minutes.

## Goals / Non-Goals

**Goals:**
- A polling caller can tell that a run is alive and roughly how far it has got.
- No new tables or migration, and nothing added to the ingestion hot path beyond a field write.

**Non-Goals:** (see proposal) live per-source counts, progress in `sources://status`, persisting
progress across restarts.

## Decisions

### D1. Keep the latest event on `ActiveRun`, in memory
`publish()` stores the event and `clock.instant()` in a `volatile` field on `ActiveRun` before
notifying listeners. A new method `IngestionRunService.progress(String runId)` returns
`Optional<LiveProgress>`: present only when the active run has that id, isn't closed, and has
published at least one event. `LiveProgress` = `(source, message, done, total, updatedAt)`.
*Alternative:* write progress to `ingestion_run` in the database. Rejected: it adds writes per
document in the hot path, and the state is only useful while this process is running the run.

### D2. `progress` is an optional field on the get_run shape
`get_run` and `refresh_sources` (`Refresh`) gain `progress`, serialised only when non-null
(`@JsonInclude(NON_NULL)`), so finished runs look exactly as they do today. The field is filled only
when the stored status is RUNNING. That avoids a race where the run has just finished in the database
but the in-memory run hasn't closed yet. `done`/`total` keep their current meaning: the index of
the source being processed and the number of sources in the run. The `message` holds finer detail.
*Alternative:* add a running pseudo-row to `per_source`. Rejected: it changes the meaning of
per_source (finished sources) and would need partial counts that aren't tracked in one place.

### D3. Tool description says what progress is
The get_run description states that a RUNNING run carries `progress`, the latest step with its time,
so an agent polling it can report "still running: hn 120/456 fetched" rather than nothing.

## Risks / Trade-offs

- [`updated_at` stops moving during a long single step, e.g. one slow LLM call] → acceptable: the
  extraction step publishes per document. A stale `updated_at` is itself useful as a sign of a stall.
- [A RUNNING run with no `progress` (orphan after restart, or before its first event)] → documented
  in the spec. Restarts mark orphans FAILED at startup, so the window is small.
