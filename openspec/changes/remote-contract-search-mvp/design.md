## Context

Greenfield, single-user, local-only. The user is looking for remote contract/freelance work worldwide. The main goal is a useful agentic surface (MCP tools, resources and prompts) used from Claude Code and Claude Desktop. Ingestion and extraction need to be solid but are deliberately kept simple. Security is deferred.

```
           Claude Code ──HTTP──┐
                               ├──▶ /mcp  (127.0.0.1, no auth)
 Claude Desktop ─mcp-remote────┘        │
                                        ├─ prompts    triage_new
                                        ├─ resources  profile://me  job://{id}  sources://status
                                        └─ tools      read:    search_jobs get_job get_run
                                                      write:   set_job_status
                                                      trigger: refresh_sources
                                                       │
                     ┌─────────────────────────────────┴──────────────────┐
                     ▼                                                    ▼
             job store (Postgres + pgvector)  ◀── extract + embed ◀── raw_document ◀── connectors
                                                                                       ▲
                                                                     scheduler / refresh_sources
```

## Goals / Non-Goals

**Goals:**
- One end-to-end path: source → raw → extracted posting → MCP search → triage, usable daily.
- An MCP contract built for agents: compact results, visible defaults, safe retries, clear errors.
- Raw data kept so extraction can be iterated cheaply.
- Structure ready for deferred work (OAuth scopes, dedupe, more sources) without contract changes.

**Non-Goals:**
- Authentication, multi-user support, hosting.
- Scraping sites without APIs/feeds; headless browsers.
- Dedupe clustering, fit scoring, rate analytics (see proposal Non-goals).

## Decisions

### D1. Ingest broadly, filter at query time
Connectors pull everything in their configured categories. All user criteria (engagement, rate, eligibility, skills, recency) are applied by `search_jobs`.
*Alternative:* search-driven ingestion (criteria pushed into each connector). Rejected: new criteria would need a re-fetch, would not apply to history, and would duplicate filtering logic per source.

### D2. Bronze/silver split: `raw_document` → `job_posting`
Connectors produce `RawDocument {source, source_ref, url, fetched_at, content_type, body, content_hash}`. Extraction reads raw documents and writes postings, recording `extractor_version` (prompt version + model id) and a link to the raw document.
- Same `(source, source_ref)` with the same `content_hash` → only `last_seen_at` changes, no LLM call.
- Changed hash → re-extract, updating the posting in place (status and notes are kept).
- Bumping `extractor_version` lets a backfill re-extract from stored raw documents with no refetch.
*Alternative:* extract while streaming, without storing raw data. Rejected: every prompt change would mean refetching and paying again, and extraction errors couldn't be debugged.

### D3. Two interfaces: `SourceConnector` and `Extractor`
```
SourceConnector { id(); discover(since) → Discovery(refs, errors, skipped); fetch(ref) → RawDocument }
Extractor       { extract(RawDocument) → ExtractionResult(posting fields, warnings) }
```
Connectors know how to get pages; extractors know how to understand them. Remotive's JSON still goes through the LLM extractor (for eligibility, rate parsing and skills), with known structured fields passed in as hints. One HN comment is one `RawDocument`, and so is one RSS `<item>`.
`discover` returns a `Discovery` rather than a bare stream: alongside the refs it reports partial failures (one RSS feed or one Remotive category failing) and a deliberate skip (a rate-limit interval), so a run can record them for that source without losing the rest. All current sources return content during discovery, so `ListingRef` carries the body and `fetch` only packages it; a future scraping connector would do real work in `fetch`. Connectors take an `HttpFetcher`, so tests replay recorded responses.

### D3a. RSS sources are per site, not per feed
A single generic RSS connector serves any number of RSS sources, all set up in configuration:
```yaml
sources:
  jobserve:
    type: rss
    feeds: [ "${JOBSERVE_JAVA_RSS}", "${JOBSERVE_KAFKA_RSS}" ]
```
The source id is the site, and one source can have several feeds. Postings are unique by `(source, source_ref)`, so a job that appears in several overlapping saved searches on the same site is stored and extracted only once. `source_ref` is the item's `<guid>`, or its `<link>` when there is no guid. The content hash covers only the item's title, link and description, so changes to channel-level timestamps don't trigger re-extraction. Saved-search feeds should use a time window larger than the schedule interval (e.g. 24–48h for a 6h schedule), with "only new since last access" turned off: the app already detects which items are new, and server-side "seen" state would lose items after a failed run.
*Alternative:* one source per feed. Rejected: overlapping feeds would create duplicate postings and duplicate LLM calls.
In properties form this is `jobhuntr.sources.rss.<id>.feeds[0]=${ENV_VAR}`, `feeds[1]=…`: indexed entries, because a plain `feeds=a,b` value is split on commas and would break a URL that contains one. A source whose feeds are all blank (unset env vars) is not registered. Feed errors name the feed by position and host only (e.g. "feed 2 (www.jobserve.com)"), never by URL, because saved-search URLs contain personal tokens. A malformed URL is reported only as "invalid URL", and other error messages have the URL removed before they are stored.
Feeds that carry only a title or snippet are not enough for extraction. Fetching each job's detail page (HTML) is deferred, along with other scraping.

### D4. Extraction via OpenRouter, using Spring AI's OpenAI starter
`spring.ai.openai.base-url=https://openrouter.ai/api/v1` (Spring AI 2.x uses the official OpenAI Java SDK, so the URL includes `/v1`), with the model set by `JOBHUNTR_EXTRACTION_MODEL` (default `anthropic/claude-haiku-5.5`; see spike 2 results below). Output is mapped to a Java record using Spring AI structured output (`BeanOutputConverter`, prompt-based format instructions) and validated. On a parse or validation failure there is one retry with the error fed back; after that the raw document is marked `extraction_failed`.
*Alternatives:* native Anthropic starter (better Anthropic-specific features, but no easy model swapping); native JSON-schema `response_format` (support varies by model on OpenRouter). The extraction spike may switch to tool-calling-based extraction if prompt-based parsing proves unreliable.
HTML is reduced to clean text before sending, to cut tokens.
Failure handling (from the PR #4 review):
- A failed *call* (rate limit, 5xx, timeout, after the SDK's own retries) leaves the document PENDING for the next run. Only an answer that is invalid twice marks it `extraction_failed`.
- A missing API key is not a source error: documents stay PENDING and the run reports it as progress.
- If the local embedding model can't load, extraction stops before any LLM call.
- If re-extraction finds that a document is no longer a job, the existing posting is kept (it may carry the user's status and notes) and gets the warning `NOT_A_JOB: …`, which search can use to hide it.
- Re-extraction never changes `first_seen_at` / `last_seen_at`: both come from the raw document's fetch history.

**Spike 2 results (2026-12-11):** 32 real documents (15 HN incl. 2 non-jobs, 8 JobServe RSS, 9 Remotive), hand-labelled; prompt `extract-v1`; field accuracy counted only where a label exists (labels: `src/test/resources/fixtures/extraction/labels.json`, harness: `ExtractionSpikeTest`). Rate column uses the corrected label for `remotive-2091168`.

| model | parse fail | is_job | engagement | work_mode | remote_scope | regions | rate | ≈ $ / 1000 docs | avg s |
|---|---|---|---|---|---|---|---|---|---|
| anthropic/claude-haiku-5.5 | 0/32 | 32/32 | 28/29 | 28/30 | 15/15 | 19/19 | 30/30 | 0.80 | 4.9 |
| openai/gpt-6-luna | 0/32 | 32/32 | 29/29 | 30/30 | 17/18 | 18/19 | 30/30 | 0.49 | 4.5 |
| deepseek/deepseek-v4-flash | **3/32** (9 retries) | 29/29 | 27/27 | 28/28 | 17/17 | 17/17 | 28/28 | 0.46 | 8.1 |
| anthropic/claude-sonnet-5.5 (reference) | 0/32 | 32/32 | 29/29 | 29/30 | 17/17 | 19/19 | 30/30 | 9.70 | 2.5 |

- **Prompt-based structured output is reliable** for Haiku, Luna and Sonnet (0 parse failures, 0 retries), so there's no need to switch to tool-calling extraction.
- **Default: `anthropic/claude-haiku-5.5`.** It matches the reference on everything except two `work_mode=UNKNOWN` on Remotive and one `engagement=UNKNOWN`, all cautious misses rather than wrong values. GPT-6 Luna is equivalent and about 40% cheaper; its one eligibility miss (a "Remote with occasional travel, UK" contract → UNCLEAR, no regions) is more consequential. Switching is config-only. At expected volumes (tens to a few hundred new documents a day) either costs cents a day.
- **DeepSeek V4 Flash is rejected for now:** it's a reasoning model, and on 3 documents it used the whole `max_tokens` (1500) on reasoning, returning empty content even after the retry (9% > 5% threshold). It might work with reasoning disabled or a bigger budget, but there's no reason to prefer it.
- **Prompt v2 notes (task 6.1, applied in `extract-v2`):** tell the model that Remotive listings are remote by definition (fixes the `work_mode=UNKNOWN` misses); prefer the most specific rate in the body over summary fields (Remotive `salary` said "$25k–$35k" while the body said "$16.50/hour").
- **OpenRouter batch:** `:batch` model variants (about half price) can't be called through `chat/completions`; they need OpenRouter's separate batch API. Possible later for scheduled runs, but not a drop-in.
- **Account setup gotcha:** OpenRouter workspace guardrails can allowlist models, which gives a 404 "Model blocked by guardrail". The chosen model must be allowed in the workspace's *Model & provider access* guardrail; changes take about a minute to apply. README (task 9.1) should mention this.

### D5. Local embeddings (ONNX)
all-MiniLM-L6-v2 (384 dims), run locally and stored in pgvector. Embedded text: title + company + summary + skills.
**Implementation (task 6.5):** Spring AI's `TransformersEmbeddingModel` can't run on an Intel Mac. It pools through DJL's PyTorch engine, and DJL ships no PyTorch, or tokenizer after 0.28.0, for osx-x86_64. So `LocalEmbedder` runs the model with ONNX Runtime directly, which supports Intel Macs, Apple Silicon and Linux. It mean-pools over the attention mask and L2-normalises, matching sentence-transformers' output. It uses only the `spring-ai-transformers` module (tokenizer file and ONNX Runtime) with the PyTorch engine excluded, and pins `ai.djl.huggingface:tokenizers` to 0.28.0, the last release with an Intel Mac native library. The jar holds only a Git LFS pointer for `model.onnx`, so the model (~90 MB) is downloaded once on first use into `~/.cache/jobhuntr` (`jobhuntr.embedding.cache-dir`) and checked against the SHA-256 in that pointer. Embedding itself makes no network calls.
*Alternative:* remote embeddings. Rejected for v1: cost, an extra dependency, and uncertain availability on OpenRouter. Local is deterministic and offline.

How embeddings fit with the LLMs:
- **Two separate models.** The extraction LLM (OpenRouter) turns raw text into posting fields; the ONNX model turns posting text into vectors. Neither reads the other's output format: the only link is text (the extracted title, summary and skills are what gets embedded). No LLM ever sees a vector, so any embedding model can be paired with any LLM. (Anthropic offers no embeddings API anyway.)
- **The same model embeds postings and queries.** `search_jobs` embeds its free-text `query` with the same local model and compares it in pgvector. Changing the embedding model, or its dimensions, means re-embedding every stored posting.
- **Cost and batching.** Embedding is free (no API calls). Batching (`EmbeddingModel.embed(List)` in chunks after a run) is only for speed. The paid step is extraction, where cost is kept down by the content-hash skip (D2), a cheap model (D4), and HTML-to-text reduction.
- **This is agentic RAG.** The MCP client (Claude Code/Desktop) decides when to retrieve, by calling `search_jobs` (vector + SQL filters) and `get_job`. It receives text and reasons over it, e.g. in `triage_new`. There is no chunk-and-inject pipeline: postings are short enough for `get_job` to return them whole, so embeddings act as a semantic search filter, and judgement stays with the client LLM.

### D6. Data model (Postgres, Flyway)
- `raw_document(id, source, source_ref, url, fetched_at, content_hash, content_type, body, extraction_state, extractor_version, error)`, unique `(source, source_ref)`.
- `job_posting(id text 'jp_xxxxxx', raw_document_id, source, source_ref, url, title, company, engagement, rate_text, rate_min, rate_max, currency, rate_period, usd_day_est, rate_confidence, work_mode, remote_scope, allowed_regions text[], tz_overlap, skills text[], summary, description, posted_at, first_seen_at, last_seen_at, status, attributes jsonb, extraction_warnings text[], extractor_version, embedding vector(384))`.
- `job_status_event(id, job_id, status, note, at)`.
- `ingestion_run(id 'run_n', started_at, finished_at, status, trigger)` + `ingestion_run_source(run_id, source, fetched, unchanged, extracted, new_jobs, failed, error)`.
Short prefixed ids (`jp_`, `run_`) make it easy for agents to spot ids and correct their own mistakes.

### D7. USD/day normalisation
`usd_day_est` is derived from rate and period using fixed conversion rules: hourly × 8, weekly ÷ 5, monthly ÷ 21, yearly ÷ 220. A currency missing from the FX table gives no estimate and an extraction warning. The FX table (`jobhuntr.normalisation.usd-per.<CODE>`), skill alias table (`normalisation/skill-aliases.yaml`) and region table (`normalisation/regions.yaml`, tokens may include other tokens) are all config. `posted_at` comes from source metadata (Remotive `publication_date`, RSS `pubDate`); it is null for HN comments, where `first_seen_at` serves for recency. Currency is converted with a static configurable FX table (no live FX in v1). `rate_confidence` ∈ {STATED, INFERRED, NONE}.

### D8. Eligibility filtering
`work_mode` ∈ {REMOTE, HYBRID, ONSITE, UNKNOWN} says *whether* the job is remote (added after spike 2: all 8 JobServe samples were hybrid UK roles, which `remote_scope` alone would have shown as eligible to anyone in the UK). `search_jobs` filters on `work_modes`, defaulting to the profile's `work_modes` (default [REMOTE]); UNKNOWN is included only with `include_unclear`. For HYBRID/ONSITE postings, `allowed_regions` holds the office country, so eligibility below still applies when a user opts in to them.
`remote_scope` ∈ {WORLDWIDE, REGION_RESTRICTED, TIMEZONE_RESTRICTED, UNCLEAR} says *who* may work remotely. `allowed_regions` holds ISO country codes plus region tokens (EU, EEA, EMEA, AMERICAS, APAC, LATAM, US, UK…). A static region→countries map decides whether a country is eligible. A posting is eligible for country C if it is WORLDWIDE; or REGION_RESTRICTED with C in an allowed region; or TIMEZONE_RESTRICTED (v1 treats these as eligible but flagged; a timezone-overlap computation is deferred); or UNCLEAR when `include_unclear` is set.

### D9. Profile file supplies defaults; `applied_filters` echoed back
The profile is a YAML file at a configured path (default `./profile.yaml`), reloaded on every request (it's tiny). `search_jobs` fills any omitted argument from the profile, and always returns `applied_filters` so the agent can see and explain hidden defaults.

### D10. MCP transport and tool design
Spring AI MCP server starter (WebMVC, streamable HTTP) at `/mcp`, with `server.address=127.0.0.1`. Tools, resources and prompts are declared with Spring AI MCP annotations. Each tool has a group (read/write/trigger) recorded in code and MCP annotations (`readOnlyHint`, `idempotentHint`, `destructiveHint=false`). Results are JSON text. Errors are tool results with `isError=true` and a message that says what to do next. Claude Desktop uses `npx mcp-remote http://127.0.0.1:8080/mcp`.

### D11. Async runs; progress only while the caller waits
Runs execute on a single-thread executor. Only one run executes at a time; a second request while one is running attaches to the existing run (`already_running: true`). The scheduler uses the same path (`trigger=SCHEDULED`) at a configurable cron (default every 6h).

MCP progress notifications belong to an open request (found in spike 1), so `refresh_sources` takes a `wait` flag:
- `wait=false` (default): returns `{run_id, status: RUNNING, already_running}` immediately; the client polls `get_run`.
- `wait=true`: the call stays open while the run executes. If the client supplied a progress token, per-source progress is streamed (e.g. "remotive: 40/120 fetched", "extracting 12/37"). The call returns the finished run summary (same shape as `get_run`). If the run exceeds `wait_timeout_seconds` (default 300, max 600), it returns `status: RUNNING` and the `run_id`, and the run carries on in the background.
- Waiting on an already-running run (`already_running: true`, `wait=true`) streams that run's remaining progress.

The run service publishes progress events to an in-process listener; a waiting tool call subscribes for the run's lifetime and turns events into `notifications/progress`. Runs never depend on a client being connected.
*Alternative:* poll-only (no progress). Rejected: progress during a manual refresh is the main way to see that ingestion is alive, and it exercises the MCP progress feature this project is meant to learn.

### D12. `triage_new` embeds the profile
**What it is:** an inbox-sorting workflow, not a fetch. Jobs arrive via `refresh_sources` or the schedule and land as status NEW, meaning not yet reviewed. Running `/triage_new` has Claude go through those NEW jobs and propose SHORTLIST, DISMISS or LEAVE for each, show a table, and update statuses once you confirm. "Triage" means fast sorting by priority, as in an emergency room. It's an MCP *prompt* rather than a tool because it's a multi-step workflow driven by Claude's judgement: the server only supplies the instructions and the profile, and Claude does the reasoning and tool calls.

A typical day: the schedule ingests 40 jobs at 06:00 → at 09:00 you run `/triage_new` → Claude shortlists 5, dismisses 32 (e.g. US-only, rate too low) and leaves 3 for you to read → you confirm → the NEW pile is empty.

The prompt returns messages that embed the profile content plus instructions (search NEW → inspect unclear ones → classify SHORTLIST / DISMISS / LEAVE → table → confirm → bulk `set_job_status`). This doesn't depend on either client's resource UX. LEAVE means no status write.

## Risks / Trade-offs

- [Claude Desktop cannot reach a localhost HTTP server directly] → `mcp-remote` bridge; checked in the client spike (task group 1).
- [Structured output through OpenRouter is unreliable for the chosen model] → validation + one retry; spike on ~30 real postings; fall back to tool-calling extraction or a different model.
- [Extraction misreads eligibility or rates] → `extraction_warnings`, `rate_confidence`, `include_unclear` default true; re-extraction is cheap thanks to raw storage.
- [LLM cost grows with volume] → content-hash skip; cheap model; HN threads are bounded (one per month).
- [Profile defaults hide results] → `applied_filters` echo; every default can be overridden per call.
- [No auth: any local process can call write tools] → loopback binding only; scopes come later via tool groups.
- [Static FX table drifts] → acceptable for ranking/filtering; the rate text is always kept.
- [Source APIs change or rate-limit] → connector failures are isolated per source in a run and reported in `get_run` / `sources://status`.

## Migration Plan

Greenfield; no migration. Schema managed by Flyway from V1. Rollback = drop the docker volume.

## Open Questions

- ~~Exact OpenRouter model slug and price; settled in the extraction spike.~~ **Settled:** `anthropic/claude-haiku-5.5`, about $0.80 per 1000 documents; see D4 spike 2 results.
- ~~Whether Spring AI's current MCP annotations expose progress notifications and tool annotation hints cleanly, or need the lower-level server API; settled in the client spike.~~ **Settled (spike 1, 2026-12-11):** Spring Boot 4.2.0 + Spring AI 2.1.0 (`spring-ai-starter-mcp-server-webmvc`, `protocol=STREAMABLE`, `type=SYNC`). Everything works with annotations alone, no low-level API needed:
  - `@McpTool(annotations = @McpAnnotations(readOnlyHint…, idempotentHint…, destructiveHint…))` shows up correctly in `tools/list`;
  - `@McpResource(uri = "x://{id}")` registers as a resource template;
  - `@McpPrompt` with `@McpArg` works, returning `GetPromptResult`;
  - a tool that takes `McpSyncRequestContext` can call `ctx.progress(p -> p.progress(i).total(n).message(..))`. Over streamable HTTP these are sent as SSE `notifications/progress` events *while the call is open*, then the result follows.
  - Binding to `server.address=127.0.0.1` was confirmed: the LAN IP is refused.
  - **Claude Code @-mentions attach only *listed* (fixed) resources.** `@jobhuntr:spike://item/static` attached its content; `@jobhuntr:spike://item/42` (an address from a template) attached nothing, though the server answers it if read explicitly. So `profile://me` and `sources://status` (fixed) can be @-mentioned, while `job://{id}` can't: for a single job, `get_job` is the primary path, and the template is for clients and agents that read resources explicitly. Anything users should @-mention later (e.g. a shortlist) must be a fixed, listed resource.
  - **Claude Desktop (via `mcp-remote`) works**: the tool, the prompt and the fixed resource all appear. Desktop delivers prompts and resources as *attached files*: the prompt appears under **+ → Plugins**, the fixed resource under **+ → Plugins → Files**, and templates aren't offered. So `triage_new`'s text must read as complete instructions on its own, since in Desktop it arrives as an attachment rather than as the user's message.
  - **Desktop config gotcha:** Desktop builds PATH from every installed nvm version, oldest first, so `npx` (which uses `#!/usr/bin/env node`) ran under Node 12 and failed with `Cannot find module 'node:path'`. Fix: an explicit `env.PATH` with Node ≥18 first in the server entry. README (task 9.1) must show this:
    ```json
    "jobhuntr": {
      "command": "<path-to-node-24>/bin/npx",
      "args": ["-y", "mcp-remote", "http://127.0.0.1:8080/mcp"],
      "env": { "PATH": "<path-to-node-24>/bin:/usr/local/bin:/usr/bin:/bin" }
    }
    ```
  - Spring AI 2.1 also offers `protocol=STATELESS` and `MODERN` (a newer MCP revision); STREAMABLE is kept for client compatibility.
- ~~D11 conflict found in spike 1 (progress after the call returns).~~ **Resolved 2026-12-11:** option (a), a `wait` flag; see D11.
- ~~Remotive category set to ingest.~~ **Settled 2026-12-11:** the original slugs (software-dev, devops-sysadmin) are outdated. Defaults are now `software-development, devops, data, artificial-intelligence` (current list at https://remotive.com/api/remote-jobs/categories). Remotive's API terms: at most 4 fetches a day is advised and more than 2 requests a minute counts as excessive; listings must link back to Remotive and credit it as the source; jobs are delayed 24h; each request returns only the latest ~13 jobs. The connector therefore spaces category requests 35s apart and skips the source if it was fetched within the last 5h. The last fetch is read from run history (so it survives restarts), and the interval is shorter than the 6h schedule because equal values would skip every other scheduled run on timing jitter. Remotive will be a small source.
