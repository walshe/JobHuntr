## MODIFIED Requirements

### Requirement: MCP transport
The system SHALL expose an MCP server over streamable HTTP at path `/mcp`, bound to 127.0.0.1 only. The server SHALL advertise the tools, resources and prompts capabilities. Authentication SHALL be off unless `jobhuntr.mcp.auth.enabled` (env `JOBHUNTR_MCP_AUTH`) is true, in which case the endpoint SHALL require OAuth bearer tokens as defined in the mcp-authorization capability. The default SHALL be off. With authentication off the server SHALL accept MCP requests without credentials and SHALL NOT publish OAuth discovery metadata.

#### Scenario: Claude Code connects
- **WHEN** Claude Code is configured with an HTTP MCP server at `http://127.0.0.1:8080/mcp` and authentication is off
- **THEN** it SHALL list the five tools, three resources and the triage_new prompt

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
Each tool SHALL belong to exactly one group: read (search_jobs, get_job, get_run), write (set_job_status) or trigger (refresh_sources). Read tools SHALL carry readOnlyHint=true. set_job_status SHALL carry readOnlyHint=false, idempotentHint=true, destructiveHint=false. refresh_sources SHALL carry readOnlyHint=false, destructiveHint=false. Each group SHALL map to one OAuth scope: read to `jobs:read`, write to `jobs:write`, trigger to `jobs:trigger`; resources and prompts SHALL count as read. The scope SHALL be enforced only when authentication is on.

#### Scenario: Annotations advertised
- **WHEN** a client lists tools
- **THEN** search_jobs SHALL report readOnlyHint true and set_job_status SHALL report idempotentHint true

#### Scenario: Group decides the scope
- **WHEN** authentication is on and a tool is called
- **THEN** the scope required SHALL be the one mapped from that tool's group, with no per-tool override
