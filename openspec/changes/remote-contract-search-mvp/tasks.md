## 1. Spike: MCP clients (risk: Desktop/Code connectivity, Spring AI MCP features)

- [x] 1.1 Scaffold a Spring Boot (Java) project with the Spring AI BOM and the MCP server WebMVC starter; bind to 127.0.0.1:8080 with the endpoint at `/mcp`
- [x] 1.2 Add a throwaway tool, a resource template and a prompt using Spring AI MCP annotations; set readOnlyHint/idempotentHint and confirm they appear in tools/list
- [x] 1.3 Connect Claude Code (`claude mcp add --transport http`) and verify the tool, resource (@-mention) and prompt (slash command) all work
- [x] 1.4 Connect Claude Desktop via `npx mcp-remote http://127.0.0.1:8080/mcp` and verify the same
- [x] 1.5 Verify a long-running tool can send progress notifications; record findings (and any API gaps) in design.md Open Questions

## 2. Spike: extraction via OpenRouter (risk: structured output reliability, cost)

- [x] 2.1 Configure the Spring AI OpenAI starter with the OpenRouter base URL, API key from env, and a configurable model slug
- [x] 2.2 Collect ~30 real samples (Remotive listings + HN comments + a few RSS items, e.g. JobServe) as fixtures under src/test/resources
- [x] 2.3 Implement a draft extraction record + prompt with BeanOutputConverter; run over the fixtures and measure parse failures, rate parsing accuracy and remote-scope accuracy
- [x] 2.4 Compare at least two models on the fixtures (quality, tokens, cost); choose a default and record it in design.md; switch to tool-calling extraction if prompt-based parsing fails >5%

## 3. Infrastructure and schema

- [x] 3.1 Add docker-compose with Postgres + pgvector, and Spring datasource configuration
- [x] 3.2 Add Flyway V1 migration: raw_document, job_posting (with vector(384)), job_status_event, ingestion_run, ingestion_run_source, plus indexes (unique source+source_ref, status, work_mode, first_seen_at, usd_day_est, GIN on skills/allowed_regions, vector index)
- [x] 3.3 Add id generators for `jp_xxxxxx` and `run_<n>`
- [x] 3.4 Set up Testcontainers (pgvector image) for integration tests

## 4. Candidate profile

- [x] 4.1 Implement profile YAML model + loader with change detection (re-read when content changes) and error capture
- [x] 4.2 Add a sample `profile.example.yaml`, and gitignore `profile.yaml`
- [x] 4.3 Tests: valid load, edit takes effect, missing/invalid file yields no defaults plus a reported error

## 5. Source ingestion

- [x] 5.1 Define SourceConnector, ListingRef, RawDocument; config-driven enable/disable
- [x] 5.2 Implement raw document storage with content-hash change detection (unchanged → touch last_seen; changed → queue extraction)
- [x] 5.3 Implement Remotive connector with configurable categories
- [x] 5.4 Implement HN connector: locate current and previous month's "Who is hiring?" threads via Algolia by title, one raw document per top-level comment (no Freelancer threads)
- [x] 5.4a Implement the generic RSS connector: config-defined sources (id → feed URLs, env-var substitution), one raw document per item, source_ref = guid (else link), item-level content hash, per-feed error capture within a source
- [x] 5.4b Add a JobServe saved-search feed as the first RSS source; check that items carry a full description and a stable guid, and record findings in design.md
- [x] 5.5 Implement the ingestion run service: single-run lock, per-source isolation and counts, run/run_source persistence, in-process progress events that a waiting caller can subscribe to
- [x] 5.6 Add the scheduled trigger (configurable cron, default every 6h)
- [x] 5.7 Tests for connectors (recorded HTTP fixtures), change detection and run concurrency behaviour, including RSS: duplicate guid across feeds, missing guid, empty feed, one feed failing

## 6. Posting extraction

- [x] 6.1 Productionise the extraction record (incl. work_mode), prompt (versioned; apply the prompt v2 notes in design D4) and HTML-to-text cleaning from the spike
- [x] 6.2 Implement validation + single retry with the error fed back, and marking of extraction_failed / skipped; refuse to extract (clear error, documents stay PENDING) when `ExtractionConfigCheck.apiKeyConfigured()` is false
- [x] 6.3 Implement rate normalisation (period rules, static FX table config, rate_confidence)
- [x] 6.4 Implement skill alias table (config) and region token → country map
- [x] 6.5 Wire the local ONNX embedding model and embed title+company+summary+skills
- [x] 6.6 Implement upsert of postings preserving id, status, history and first_seen_at on re-extraction
- [x] 6.7 Implement re-extraction of documents with an outdated extractor_version (admin endpoint or startup flag)
- [x] 6.8 Tests: normalisation unit tests (hourly, yearly, none), alias mapping, re-extraction preserves status

## 7. Job store queries and status

- [x] 7.1 Implement the query builder: engagement, work modes, eligibility (country/region map, include_unclear), min rate with include_unrated, status, skills any-of, first_seen_after
- [x] 7.2 Implement semantic search via pgvector combined with filters; sorts relevance/newest/rate; cursor pagination
- [x] 7.3 Implement status change service with events, no-op on same status, bulk semantics (updated/unchanged/not_found)
- [x] 7.4 Integration tests covering the job-store spec scenarios (eligibility, unrated inclusion, pagination stability, status no-op)

## 8. MCP surface

- [x] 8.1 Remove spike stubs; establish tool grouping (read/write/trigger) and the shared isError error mapping
- [x] 8.2 Implement `search_jobs` with profile defaults, duration parsing for first_seen_after, applied_filters (with origin) and compact rows
- [x] 8.3 Implement `get_job` with description truncation, listings, history and extraction info
- [x] 8.4 Implement `set_job_status` (bulk, idempotent)
- [x] 8.5 Implement `refresh_sources` (async, already_running, source validation, `wait`/`wait_timeout_seconds` with progress streamed only while waiting, attach-to-running-run) and `get_run`
- [x] 8.6 Implement resources `profile://me`, `job://{id}` (markdown) and `sources://status`
- [x] 8.7 Implement the `triage_new` prompt (embedded profile, limit, autoapply)
- [x] 8.8 Write tool descriptions for agents (enum values, defaults, "since" semantics, id format)
- [x] 8.9 MCP integration tests using the Spring AI MCP client against the running server, covering the mcp-surface spec scenarios

## 9. End-to-end check and docs

- [ ] 9.1 README: prerequisites, docker-compose up, OPENROUTER_API_KEY, profile setup, Claude Code and Claude Desktop (mcp-remote) configuration, including the explicit `env.PATH` for Desktop (see design.md spike 1 findings) and the OpenRouter guardrail allowlist (design D4)
- [ ] 9.2 Manual end-to-end: refresh_sources → get_run → search_jobs → /triage_new in Claude Code and Claude Desktop; fix issues found
