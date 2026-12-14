## Why

Remote contract and freelance roles are spread across many boards, and their eligibility rules ("US only", "EU timezones", "worldwide") are buried in free text, which makes finding roles you can actually take slow and repetitive. This change builds a thin end-to-end slice: ingest postings from remote boards, use an LLM to extract them into one normalised store, and expose that store to Claude Code and Claude Desktop through an MCP server. Search and triage can then be done conversationally. The project is also a deliberate vehicle for learning Spring AI and the MCP agentic surface (tools, resources, prompts).

## What Changes

- New Java / Spring Boot / Spring AI application with Postgres + pgvector, run locally via docker-compose.
- Source ingestion from Remotive (structured JSON API), Hacker News "Who is hiring?" threads (unstructured comments via the HN Algolia API), and a generic RSS connector so job-board feeds (e.g. JobServe saved-search feeds) can be added through configuration alone. Ingest is broad; all filtering happens at query time.
- Raw fetched documents are stored unchanged (bronze) and keyed by content hash, so unchanged pages are never re-extracted and extraction can be re-run when prompts or models change.
- LLM extraction via OpenRouter (Spring AI OpenAI-compatible starter) into a normalised `job_posting` record. First-class fields: engagement type, work mode (remote / hybrid / on-site), remote scope, allowed regions, timezone overlap, rate with a USD/day estimate and a confidence level. Embeddings are computed locally.
- Inbox-style status model for postings (NEW → SHORTLISTED → APPLIED → IN_PROCESS → OFFER, plus REJECTED / DISMISSED), with notes and history.
- A candidate profile (a YAML file the user edits) supplies search defaults and triage judgement criteria.
- MCP server over streamable HTTP bound to localhost, with:
  - tools `search_jobs`, `get_job`, `set_job_status`, `refresh_sources`, `get_run`, grouped read / write / trigger and carrying MCP tool annotations;
  - resources `profile://me`, `job://{id}`, `sources://status`;
  - the prompt `triage_new`.
- Ingestion runs on a schedule and on demand (asynchronously, with progress notifications).

## Capabilities

### New Capabilities
- `source-ingestion`: Source connector abstraction, the Remotive, HN and generic RSS connectors, scheduled and manual ingestion runs, run tracking, and raw document storage with content-hash change detection.
- `posting-extraction`: LLM extraction of raw documents into normalised postings: field definitions, rate normalisation, remote-scope classification, extraction versioning and warnings, and embeddings.
- `job-store`: The normalised posting store, status lifecycle and history, and filtered/semantic query capability.
- `candidate-profile`: The user-edited profile file, its fields, and how it supplies defaults.
- `mcp-surface`: MCP transport, tools (parameters, defaults, return shapes, annotations), resources, and the `triage_new` prompt.

### Modified Capabilities
<!-- None: greenfield project -->

## Non-goals / Deferred

- Authentication / OAuth on the MCP endpoint (tools are grouped read / write / trigger so they can map onto scopes later). The endpoint is protected only by binding to 127.0.0.1.
- Cross-site deduplication into "opportunity" clusters (the `listings` count is reserved in the contract).
- Fit scoring against the profile, rate statistics, and `rate_stats` tool.
- Prompts `weekly_digest` and `draft_pitch`; MCP elicitation and sampling.
- `update_profile` tool (the profile is edited as a file).
- Headless-browser scraping and sites without APIs/feeds (LinkedIn, Indeed, etc.).
- Multi-user support and hosted deployment.

## Impact

- New codebase (greenfield): Spring Boot application, Flyway migrations, docker-compose for Postgres + pgvector.
- External dependencies: OpenRouter (API key required, per-call cost), Remotive API, HN Algolia API, and any configured RSS feeds (personal feed URLs supplied via env vars). Spring AI starters for OpenAI-compatible chat, ONNX transformers embeddings, pgvector, and the MCP server.
- Client setup: Claude Code connects over HTTP directly; Claude Desktop connects via the `mcp-remote` stdio bridge.
