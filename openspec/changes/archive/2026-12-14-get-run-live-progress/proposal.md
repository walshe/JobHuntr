## Why

During the MVP's manual end-to-end check, the first ingestion run took about 11 minutes, and
`get_run` returned `per_source: []` until each source finished. Anything that polls (`wait=false`,
or Claude Code moving a `wait=true` call to the background after 2 minutes) therefore saw no sign of
life for most of the run. The server already produces progress events for waiting callers. A
polling caller should see the latest one too.

## What Changes

- While a run is RUNNING, `get_run` returns a `progress` object: `{source, message, done, total,
  updated_at}`. These are the latest progress event the run published (e.g. "hn: 120/456 fetched",
  "hn: extracting 40/423") and when it arrived.
- `refresh_sources` returns the same `progress` whenever its result has status RUNNING, i.e. on a
  `wait=true` timeout.
- `progress` is left out when the run has finished, and when this server process has no live state
  for the run: one that hasn't published an event yet, or a run left over from before a restart.
- `per_source` is unchanged: it still lists finished sources only.

## Capabilities

### New Capabilities

(none)

### Modified Capabilities

- `mcp-surface`: the get_run requirement adds the optional `progress` object for running runs, and
  refresh_sources' RUNNING result carries it as well.

## Impact

- `IngestionRunService`: remember each active run's latest `RunProgress` and when it arrived, and
  expose it by run id.
- `RunTools`: add `progress` to the get_run and refresh_sources results (omitted when null).
- `McpSurfaceTest`: a running run shows progress through get_run, and a finished run doesn't.
- No schema migration: progress is in-memory only.

## Non-goals / Deferred

- Live counts for the source in progress (fetched/extracted so far) in `per_source`. `message`
  already carries them as text.
- Adding progress to `sources://status`. It already names `running_run_id`, and get_run is one call
  away.
- Persisting progress across restarts. A run interrupted by a restart is marked FAILED at startup
  anyway.
