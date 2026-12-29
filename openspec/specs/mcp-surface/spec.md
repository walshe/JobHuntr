# mcp-surface Specification

## Purpose
TBD - created by archiving change remote-contract-search-mvp. Update Purpose after archive.
## Requirements
### Requirement: MCP transport
The system SHALL expose an MCP server over streamable HTTP at path `/mcp`, bound to 127.0.0.1 only. The server SHALL advertise the tools, resources and prompts capabilities. Authentication SHALL be off unless `jobhuntr.mcp.auth.enabled` (env `JOBHUNTR_MCP_AUTH`) is true, in which case the endpoint SHALL require OAuth bearer tokens as defined in the mcp-authorization capability. The default SHALL be off. With authentication off the server SHALL accept MCP requests without credentials and SHALL NOT publish OAuth discovery metadata.

#### Scenario: Claude Code connects
- **WHEN** Claude Code is configured with an HTTP MCP server at `http://127.0.0.1:8080/mcp` and authentication is off
- **THEN** it SHALL list the six tools, three resources and the triage_new prompt

#### Scenario: Claude Desktop connects via bridge
- **WHEN** Claude Desktop is configured to launch `mcp-remote` pointing at `http://127.0.0.1:8080/mcp` and authentication is off
- **THEN** the same tools, resources and prompt SHALL be available

#### Scenario: Not reachable off-host
- **WHEN** a connection is attempted to the server from another host
- **THEN** it SHALL be refused, whether authentication is on or off

#### Scenario: No discovery metadata when off
- **WHEN** authentication is off and a client requests `/.well-known/oauth-protected-resource` or `/.well-known/oauth-protected-resource/mcp`
- **THEN** the server SHALL respond 404

#### Scenario: Mode is logged at startup
- **WHEN** the application starts
- **THEN** it SHALL log whether MCP authentication is off or OAuth, and with OAuth the issuer it trusts

### Requirement: Tool groups and annotations
Each tool SHALL belong to exactly one group: read (search_jobs, get_job, get_run), write (set_job_status, prepare_application) or trigger (refresh_sources). Read tools SHALL carry readOnlyHint=true. set_job_status SHALL carry readOnlyHint=false, idempotentHint=true, destructiveHint=false. refresh_sources SHALL carry readOnlyHint=false, destructiveHint=false. prepare_application SHALL carry readOnlyHint=false, destructiveHint=true, idempotentHint=false, openWorldHint=true. Each group SHALL map to one OAuth scope: read to `jobs:read`, write to `jobs:write`, trigger to `jobs:trigger`; resources and prompts SHALL count as read. The scope SHALL be enforced only when authentication is on.

#### Scenario: Annotations advertised
- **WHEN** a client lists tools
- **THEN** search_jobs SHALL report readOnlyHint true and set_job_status SHALL report idempotentHint true

#### Scenario: prepare_application needs write
- **WHEN** authentication is on and prepare_application is called with a token holding only jobs:read
- **THEN** the call SHALL be refused with a message naming the jobs:write scope

#### Scenario: Group decides the scope
- **WHEN** authentication is on and a tool is called
- **THEN** the scope required SHALL be the one mapped from that tool's group, with no per-tool override

### Requirement: Tool error contract
Tool failures caused by input (unknown id, invalid enum value, out-of-range limit) SHALL be returned as tool results with isError=true and a message stating what was wrong and how to correct it, rather than as protocol errors.

#### Scenario: Unknown job id
- **WHEN** get_job is called with id "jp_zzzzzz" which does not exist
- **THEN** the result SHALL have isError=true and a message saying the id was not found and that ids can be obtained from search_jobs

### Requirement: search_jobs tool
The tool SHALL accept:
- `query` (string, optional): semantic text.
- `skills` (string[], optional): any-of, normalised through the alias table.
- `engagement` (enum[], optional): default profile.engagements.
- `work_modes` (enum[] of REMOTE|HYBRID|ONSITE, optional): default profile.work_modes, else [REMOTE].
- `eligible_for` (ISO country, optional): default profile.home_country.
- `include_unclear` (bool, optional): default true; includes postings whose remote scope is UNCLEAR or whose work mode is UNKNOWN.
- `min_rate_usd_day` (int, optional): default profile.min_rate_usd_day.
- `include_unrated` (bool, optional): default true.
- `status` (enum[], optional): default all statuses except DISMISSED.
- `first_seen_after` (string, optional): ISO-8601 instant, or a duration like "7d", "48h" or "P2W", interpreted relative to now.
- `sort` (enum relevance|newest|rate, optional): default relevance when query is given, otherwise newest.
- `limit` (int 1–50, optional): default 20.
- `cursor` (string, optional).

It SHALL return a JSON object with:
- `applied_filters`: every filter actually applied, including defaults and their origin (argument or profile);
- `results`: rows of {id, title, company, engagement, rate {text, usd_day_est, confidence}, remote {mode, scope, regions, tz}, skills (at most 6), summary, first_seen (date), status, listings (the number of postings of this job: 1 plus its copies whose source still describes a job)};
- `next_cursor` (null when no more results);
- `total_estimate`.

Rows SHALL NOT include the full description.

#### Scenario: Defaults applied and echoed
- **WHEN** search_jobs is called with no arguments and the profile has home_country IE, min_rate_usd_day 500, engagements [CONTRACT, FREELANCE]
- **THEN** applied_filters SHALL show eligible_for IE, min_rate_usd_day 500, engagement [CONTRACT, FREELANCE] and work_modes [REMOTE], each with origin "profile", plus status excluding DISMISSED

#### Scenario: Relative recency
- **WHEN** search_jobs is called with first_seen_after "7d"
- **THEN** only postings first seen within the last 7 days SHALL be returned, and applied_filters SHALL show the resolved absolute instant

#### Scenario: Invalid limit
- **WHEN** search_jobs is called with limit 500
- **THEN** the result SHALL be an isError result stating the allowed range 1–50

#### Scenario: Job with copies
- **WHEN** a job has two copies and matches the search
- **THEN** it SHALL appear once with listings 3

### Requirement: get_job tool
The tool SHALL accept `id` (required) and `description_chars` (int, optional, default 4000) and SHALL return the full posting fields, the description truncated to description_chars (with a truncation flag), listings [{source, url, posted_at}] of the job and each of its copies whose source still describes a job (the job first), status history [{status, note, at}], and extraction {model, version, warnings}. Given a copy's id, it SHALL return the job.

#### Scenario: Truncated description
- **WHEN** get_job is called for a posting with a 10,000-character description and default description_chars
- **THEN** the description SHALL be 4000 characters and truncated SHALL be true

#### Scenario: Copy id
- **WHEN** get_job is called with the id of a copy
- **THEN** it SHALL return the copy's job, whose listings include the copy's link

### Requirement: set_job_status tool
The tool SHALL accept `ids` (string[], 1–50, required), `status` (enum, required) and `note` (string, optional), apply the status to each id, and return {updated: ids changed, unchanged: ids already in that status, not_found: unknown ids, packs_queued: ids for which an application pack build was queued}. Unknown ids SHALL NOT prevent other ids from being updated. `packs_queued` SHALL list only ids in `updated` whose new status is SHORTLISTED and that had no pack folder, and SHALL be empty when application packs are off.

#### Scenario: Mixed batch
- **WHEN** set_job_status is called with ids [A (NEW), B (DISMISSED), jp_missing] and status DISMISSED
- **THEN** the result SHALL be updated [A], unchanged [B], not_found [jp_missing], packs_queued []

#### Scenario: Retry is safe
- **WHEN** the same set_job_status call is made twice
- **THEN** the second call SHALL report all ids as unchanged, packs_queued [], and create no status events

#### Scenario: Shortlisting queues packs
- **WHEN** set_job_status is called with ids [A (NEW), C (NEW, pack folder exists)] and status SHORTLISTED, with a CV variant configured
- **THEN** the result SHALL be updated [A, C] and packs_queued [A]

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

### Requirement: Resources
The server SHALL expose:
- `profile://me`: the current profile as text, including any load error;
- the resource template `job://{id}`: a markdown rendering of the posting equivalent to get_job;
- `sources://status`: each source with enabled flag, last run time, last run counts and last error.

*Note (spike 1):* Claude Code attaches only listed (fixed) resources when they are @-mentioned. `job://{id}` is a template, so it's read explicitly by clients/agents, and `get_job` is the primary way to fetch one posting.

#### Scenario: Job resource
- **WHEN** a client reads `job://jp_7f3k2q`
- **THEN** it SHALL receive markdown with title, company, rate, remote scope, status and the description

### Requirement: triage_new prompt
The server SHALL expose a prompt `triage_new` with arguments `limit` (default 25) and `autoapply` (default false). It SHALL return messages that embed the current profile content and instruct the model to: search postings with status NEW sorted newest with the given limit; call get_job for postings whose rate, remote eligibility or engagement is unclear; classify each as SHORTLIST, DISMISS or LEAVE, judging eligibility first, then rate, then skills fit, then the profile notes; show a table grouped by decision (shortlist first) with title, company, rate and a reason of at most 12 words; and then, if autoapply is false, ask for confirmation before calling set_job_status in bulk with short notes, or if autoapply is true, call it directly. LEAVE decisions SHALL result in no status change. The returned instructions SHALL NOT direct the model to call `refresh_sources`. The prompt's MCP description, as shown in client UIs, SHALL state plainly that it reviews and sorts unreviewed (NEW) postings already in the store, and does not fetch new ones.

*Purpose:* `triage_new` is a saved instruction that the user runs (a slash command in Claude Code) to go through postings they haven't reviewed yet (status NEW) and sort them into piles: shortlist, dismiss, or leave for a manual look. It's like clearing an email inbox. "Triage" means fast sorting by priority, the way an emergency room sorts patients. The prompt does **not** fetch jobs from any site; fetching is done by `refresh_sources` and the schedule. The prompt only works on postings already stored. The server does no classifying: the prompt hands Claude the user's profile and a workflow, and Claude does the judging using the read tools and `set_job_status`.

#### Scenario: Prompt does not fetch
- **WHEN** the user invokes triage_new
- **THEN** the returned instructions SHALL use only search_jobs, get_job and set_job_status, and SHALL NOT call refresh_sources

#### Scenario: Default prompt asks before writing
- **WHEN** the user invokes triage_new with no arguments
- **THEN** the returned instructions SHALL include the profile content, limit 25, and a step requiring user confirmation before any set_job_status call

#### Scenario: Autoapply
- **WHEN** the user invokes triage_new with autoapply true
- **THEN** the returned instructions SHALL direct the model to call set_job_status without asking for confirmation

### Requirement: prepare_application tool
The tool SHALL be in the write group with readOnlyHint=false, destructiveHint=true, idempotentHint=false and openWorldHint=true. It SHALL accept `id` (string, required, a job id), `cv_variant` (string, optional, default: chosen as in "CV variants and choice") and `cover_note` (string, optional, at most 2000 characters; default: the note supplied for an earlier build when it is still in the folder, otherwise drafted by the server). It SHALL build the application pack for the job synchronously, whatever the job's status, replacing the files recorded as generated in the pack's pack.json and leaving other files in the folder. It SHALL return {folder (absolute path), files (names written), cv_variant, headline, cover_note (the text written, or null), warnings (list of strings)}. Unknown ids, unknown variant names and a profile without a usable CV variant SHALL be input errors under the tool error contract, with the message listing the configured variant names where relevant.

#### Scenario: Rebuild with another variant
- **WHEN** prepare_application is called with id jp_7f3k2q and cv_variant "ai" for a job whose pack used "agentic"
- **THEN** the CV files SHALL be rebuilt from the "ai" variant, a file the user added to the folder SHALL remain, and the result SHALL report cv_variant "ai"

#### Scenario: Save Claude's note
- **WHEN** prepare_application is called with id jp_7f3k2q and a cover_note
- **THEN** cover-note.md SHALL contain that note and the result's cover_note SHALL equal it

#### Scenario: Unknown variant
- **WHEN** prepare_application is called with cv_variant "java" and the configured variants are "ai" and "agentic"
- **THEN** the result SHALL have isError=true and a message listing "ai" and "agentic"

#### Scenario: Packs not configured
- **WHEN** prepare_application is called and profile.yaml declares no cv_variants
- **THEN** the result SHALL have isError=true and a message saying to add cv_variants to profile.yaml

