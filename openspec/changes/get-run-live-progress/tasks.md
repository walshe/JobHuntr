## 1. Run service

- [x] 1.1 Store the latest `RunProgress` and its `clock.instant()` on `ActiveRun` (volatile) in `publish()`, before notifying listeners
- [x] 1.2 Add `IngestionRunService.progress(runId)` returning `Optional<LiveProgress>` (source, message, done, total, updatedAt): present only for the active, unclosed run with that id after its first event
- [x] 1.3 Unit test: no progress before the first event, the latest event while running, empty after the run closes and for other run ids

## 2. MCP surface

- [x] 2.1 Add optional `progress` (`@JsonInclude(NON_NULL)`) to the get_run result and to `Refresh`, filled only when the stored status is RUNNING
- [x] 2.2 Update the get_run and refresh_sources tool descriptions to mention `progress` on running runs
- [x] 2.3 McpSurfaceTest: get_run on a run blocked in the "slow" source shows status RUNNING, empty per_source and progress naming that source; after release, progress is absent; a wait=true timeout result carries progress
- [x] 2.4 Run the full suite and check manually: poll get_run during a real refresh and see progress messages advance
