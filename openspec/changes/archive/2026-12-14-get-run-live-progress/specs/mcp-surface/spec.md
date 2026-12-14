## MODIFIED Requirements

### Requirement: refresh_sources tool
The tool SHALL accept `sources` (string[], optional, default all enabled sources), `wait` (bool, optional, default false) and `wait_timeout_seconds` (int 1–600, optional, default 300), and SHALL start an ingestion run asynchronously. When `wait` is false it SHALL return {run_id, status, already_running} without waiting for completion. When `wait` is true it SHALL keep the call open until the run finishes or the timeout elapses, SHALL send progress notifications describing per-source fetch and extraction progress if the client supplied a progress token, and SHALL return the run summary in the get_run shape plus `already_running`; on timeout it SHALL return status RUNNING with the run_id and, when available, the `progress` object defined by get_run, and the run SHALL continue. When a run is already in progress the tool SHALL NOT start another; it SHALL return that run's id with already_running true, and with `wait` true SHALL wait on and report progress for that run. Progress notifications SHALL NOT be sent after the tool call has returned.

#### Scenario: Start run
- **WHEN** refresh_sources is called with no run in progress and wait false
- **THEN** it SHALL return a new run_id with status RUNNING and already_running false

#### Scenario: Wait with progress
- **WHEN** refresh_sources is called with wait true and a progress token, and the run finishes within the timeout
- **THEN** the client SHALL receive progress notifications during the call, and the result SHALL have status DONE or FAILED with per-source counts

#### Scenario: Wait times out
- **WHEN** refresh_sources is called with wait true and wait_timeout_seconds 5, and the run takes longer
- **THEN** the result SHALL have status RUNNING, the run_id and a `progress` object describing the run's latest step, and the run SHALL continue to completion in the background

#### Scenario: Unknown source
- **WHEN** refresh_sources is called with sources ["monster"]
- **THEN** the result SHALL be an isError result listing the valid source ids

### Requirement: get_run tool
The tool SHALL accept `run_id` (required) and return {run_id, trigger, status, started_at, finished_at, per_source: [{source, fetched, unchanged, extracted, new_jobs, failed, error}], progress?}. `per_source` SHALL list only sources that have finished in that run. While the run's status is RUNNING and this server process is executing it and has published at least one progress event, the result SHALL include `progress`: {source, message, done, total, updated_at}, which is the run's latest progress event (the source being processed, a human-readable step such as "hn: 120/456 fetched", the index of that source and the number of sources in the run) and when it was published. Otherwise `progress` SHALL be omitted.

#### Scenario: Completed run
- **WHEN** get_run is called for a finished run
- **THEN** status SHALL be DONE or FAILED, finished_at SHALL be set, and progress SHALL be absent

#### Scenario: Running run shows live progress
- **WHEN** get_run is called while the run is executing and before any source has finished
- **THEN** status SHALL be RUNNING, per_source SHALL be empty, and progress SHALL name the source being processed with its latest message and updated_at
