## MODIFIED Requirements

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

## ADDED Requirements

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
