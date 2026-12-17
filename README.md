# JobHuntr

A local, single-user service that collects remote contract job postings, extracts structured
facts from them with an LLM (engagement type, remote eligibility, day rate, skills), stores them in
Postgres with pgvector, and exposes search, status tracking and a triage workflow to Claude over
MCP.

Sources: Remotive, the monthly Hacker News "Who is hiring?" thread, We Work Remotely, Jobicy
(remote developer contracts), and RSS feeds you configure (e.g. a JobServe saved search;
Himalayas is available but off by default).

## Tech stack

| Area | Technology |
|---|---|
| Language and framework | Java 21, Spring Boot 4.2 (Spring MVC, JDBC) |
| LLM integration | [Spring AI](https://spring.io/projects/spring-ai) 2.1: OpenAI-compatible chat client pointed at [OpenRouter](https://openrouter.ai), structured output into Java records |
| Extraction model | Gemma 4 26B by default (chosen with the [eval](#evals)); any OpenRouter model can be configured |
| MCP server | Spring AI MCP server (streamable HTTP): tools, resources and a prompt for Claude |
| Embeddings | all-MiniLM-L6-v2 (384 dimensions), run in-process with ONNX Runtime; not the LLM, and no API call (model and tokenizer files come from Spring AI transformers) |
| Storage | PostgreSQL 18 with [pgvector](https://github.com/pgvector/pgvector), Flyway migrations, plain JDBC |
| Parsing | jsoup for HTML and RSS, Jackson for JSON and YAML |
| Testing | JUnit 6 (Jupiter), AssertJ, Testcontainers (real Postgres with pgvector), plus a gated LLM eval with a hand-labelled golden dataset |
| Specs and process | [OpenSpec](https://github.com/Fission-AI/OpenSpec) spec-driven changes (`openspec/`) |
| Tooling | Maven wrapper, Docker Compose, [mise](https://mise.jdx.dev) |

## How it works

JobHuntr runs locally. It pulls postings from job sources and keeps each one as a raw document. A
cheap LLM (via OpenRouter) turns each document into structured facts, and a local model embeds it
for semantic search. Claude uses the result through MCP tools.

```mermaid
flowchart LR
    subgraph clients["Claude clients"]
        CC["Claude Code"]
        CD["Claude Desktop"]
    end
    CD -- stdio --> MR["mcp-remote<br/>(npx bridge)"]
    CC -- "streamable HTTP" --> MCP
    MR -- "streamable HTTP" --> MCP

    subgraph app["JobHuntr (Spring Boot, 127.0.0.1:8080)"]
        MCP["MCP server /mcp<br/>tools · resources · triage_new prompt"]
        RUN["Ingestion run<br/>(one at a time)"]
        SCHED["Scheduler<br/>every 6h"]
        EXT["Extraction<br/>clean text → LLM → validate → normalise"]
        EMB["Local embeddings<br/>all-MiniLM-L6-v2 (ONNX)"]
        Q["Search & status<br/>filters + pgvector similarity"]
        PROF["Profile<br/>search defaults, triage criteria"]
    end

    SCHED --> RUN
    MCP -- "refresh_sources / get_run" --> RUN
    MCP -- "search_jobs / get_job / set_job_status" --> Q
    MCP -- "profile://me, defaults" --> PROF
    PROF -. reads .-> YAML[("profile.yaml")]

    RUN -- fetch --> SRC["Remotive API<br/>HN 'Who is hiring?' (Algolia)<br/>RSS feeds (JobServe, We Work Remotely,<br/>Jobicy, Himalayas)"]
    RUN --> EXT
    EXT -- "chat completion" --> OR["OpenRouter<br/>(e.g. gemma-4-26b-a4b-it)"]
    EXT --> EMB

    RUN -- "raw documents, runs" --> DB[("Postgres + pgvector<br/>(docker compose)")]
    EXT -- "job postings + vectors" --> DB
    Q --> DB
```

### Retrieval for Claude (agentic RAG)

Search is the retrieval half of a retrieval-augmented generation (RAG) setup. Claude, not JobHuntr,
decides when to retrieve: it calls `search_jobs` and `get_job` as tools, and bases its answers and
triage proposals on the postings they return rather than on what the model already knows. JobHuntr
itself never generates answers. Its only LLM call is extraction.

- **What is embedded:** each posting's title, company, LLM-written summary and normalised skills.
  The text is short, so it fits the model's 256-token input without being cut off.
- **How it is embedded:** with all-MiniLM-L6-v2 running locally under ONNX Runtime, producing
  384-dimension vectors. The extraction LLM on OpenRouter does not make the embeddings, and neither
  does any other embedding API. Embedding costs nothing and sends no data off the machine. A search
  query's text is embedded the same way at query time.
- **How results are ranked:** SQL filters (engagement, work mode, eligible country, minimum rate,
  status, recency) narrow the set first. pgvector's cosine distance to the query then ranks what is
  left. With no query text, the newest postings come first.
- **What it doesn't do:** postings are not split into chunks (one vector per posting), there is no
  keyword or hybrid ranking, and retrieval quality isn't measured yet (see [Evals](#evals)).

A typical session: refresh, then triage. Ingestion runs in the background, so the MCP call can either
wait while streaming progress, or return straight away and let you poll `get_run`.

```mermaid
sequenceDiagram
    actor U as You
    participant C as Claude
    participant J as JobHuntr
    participant S as Job sources
    participant L as OpenRouter LLM
    participant D as Postgres

    U->>C: "refresh the sources"
    C->>J: refresh_sources(wait=true)
    J->>D: create run (RUNNING)
    loop each enabled source
        J->>S: fetch listings
        J->>D: store raw documents (content hash: unchanged ones are skipped)
        loop each new or changed document
            J->>L: extract structured facts
            L-->>J: JSON (engagement, remote scope, rate, skills, …)
            J->>J: validate, normalise rate to USD/day, embed locally
            J->>D: upsert job posting (status NEW)
        end
        J-->>C: progress notification ("hn: extracting 40/423")
    end
    J->>D: finish run (DONE / FAILED)
    J-->>C: run summary (per-source counts)

    U->>C: /triage_new
    C->>J: get prompt triage_new
    J-->>C: instructions + your profile
    C->>J: search_jobs(status=[NEW])
    J->>D: filter by profile defaults
    J-->>C: compact rows + applied_filters
    C->>J: get_job(id) for unclear rows
    C-->>U: table: SHORTLIST / LEAVE / DISMISS
    U->>C: "yes"
    C->>J: set_job_status(ids, DISMISSED, note)
    J->>D: update status + history
```

## Prerequisites

- **Java 21.** Maven comes from the wrapper (`./mvnw`).
- **Docker** (Docker Desktop or similar) for Postgres + pgvector. The tests also use it, through Testcontainers.
- **An OpenRouter API key** for extraction (<https://openrouter.ai/keys>).
- **Node 18+** if you connect from Claude Desktop, which needs the `mcp-remote` bridge.

[mise](https://mise.jdx.dev) users: `mise install` sets up Java 21 and Node 24 from `mise.toml`,
and also loads `.env` into your shell.

## Setup

### 1. Start the database

```sh
docker compose up -d
```

Postgres listens on `127.0.0.1:5433` (loopback only). Flyway creates the schema when the app
starts. To use another port or other credentials, set `JOBHUNTR_DB_PORT`, `JOBHUNTR_DB_USER` or
`JOBHUNTR_DB_PASSWORD` for both compose and the app.

### 2. Configure secrets

```sh
cp .env.example .env
```

Fill in:

| Variable | Purpose |
|---|---|
| `OPENROUTER_API_KEY` | LLM extraction. Without it, ingestion still fetches but documents wait as PENDING and runs report the missing key. |
| `JOBSERVE_JAVA_RSS` | Optional. A personal JobServe RSS feed URL. **Never commit feed URLs**: they carry a personal token. |
| `JOBSERVE_RSS_2` … `JOBSERVE_RSS_8` | Optional. More JobServe saved-search feeds, one per search. Unset ones are ignored, and a job found by several feeds is stored once. |
| `WWR_RSS` | We Work Remotely feed. Defaults to the public back-end programming feed. To turn the source off, set `JOBHUNTR_SOURCES_RSS_WEWORKREMOTELY_ENABLED=false` (setting `WWR_RSS` empty also works with mise, but some IDEs and Docker drop empty variables). |
| `JOBICY_RSS` | Jobicy feed. Defaults to remote developer **contracts**; turn off with `JOBHUNTR_SOURCES_RSS_JOBICY_ENABLED=false`. |
| `HIMALAYAS_RSS` | Himalayas feed, off by default (its feed mixes all job types and can't be filtered). Set it to `https://himalayas.app/jobs/rss` to turn it on. |

`.env` is gitignored. mise loads it automatically. Without mise, export the variables yourself,
e.g. `set -a; . ./.env; set +a`.

Optional settings:

| Variable | Default | Purpose |
|---|---|---|
| `JOBHUNTR_EXTRACTION_MODEL` | `google/gemma-4-26b-a4b-it` | OpenRouter model id for extraction |
| `JOBHUNTR_INGESTION_CRON` | `0 0 */6 * * *` | Scheduled ingestion. Set it to `-` to disable. |
| `JOBHUNTR_PROFILE` | `./profile.yaml` | Candidate profile path |
| `JOBHUNTR_EXTRACTION_CONCURRENCY` | `4` | Parallel LLM calls per source |
| `JOBHUNTR_REEXTRACT` | `false` | Set it to `true` for one run after changing the model or prompt, to re-extract stored documents |

#### OpenRouter guardrails

If your OpenRouter workspace has guardrails that allowlist models, the extraction model must be in
the workspace's **Model & provider access** list. Otherwise every call fails with
`404 Model blocked by guardrail` (or "0 endpoints … matching your guardrail restrictions and data
policy": a strict data policy can also rule out every provider of a model). Changes take about a
minute to apply. The default model is `google/gemma-4-26b-a4b-it`; `mistralai/mistral-small-3.2-24b-instruct`
is a good fallback. See [Choosing a model](#choosing-a-model) for why.

**Upgrading from a version that defaulted to Haiku:** if you don't set `JOBHUNTR_EXTRACTION_MODEL`,
extraction switches to Gemma 4 26B. Add it to your guardrail allowlist first. Otherwise every new
posting waits in the queue as "temporary, will retry" and never reaches search. Stored postings keep
their existing extraction. To redo them with the new model, start once with `JOBHUNTR_REEXTRACT=true`.
That also retries postings that failed under the old 1,500-token output limit. To keep Haiku
instead, set `JOBHUNTR_EXTRACTION_MODEL=anthropic/claude-haiku-5.5`.

### 3. Create your profile

```sh
cp profile.example.yaml profile.yaml
```

Edit `profile.yaml` (gitignored). It sets your home country, timezone, minimum day rate (USD),
engagement types, work modes, core skills, things to avoid, and free-text notes. Search uses it for
defaults and `/triage_new` uses it for judgement. Edits apply on the next request; there's no need
to restart. If the file is invalid, the error appears in search results and in the `profile://me`
resource, and searches fall back to neutral defaults.

### 4. Run

```sh
./mvnw spring-boot:run
```

The MCP endpoint is `http://127.0.0.1:8080/mcp` (streamable HTTP). It has **no authentication**, so
it binds to loopback only. Don't expose it.

On first start the local embedding model (all-MiniLM-L6-v2, about 90 MB) is downloaded to
`~/.cache/jobhuntr` and checksum-verified.

Run the tests (Docker must be running) with:

```sh
./mvnw test
```

## Connect Claude

### Claude Code

The repo's `.mcp.json` already registers the server for sessions started in this directory:

```json
{ "mcpServers": { "jobhuntr": { "type": "http", "url": "http://127.0.0.1:8080/mcp" } } }
```

To use it from any directory:

```sh
claude mcp add --transport http --scope user jobhuntr http://127.0.0.1:8080/mcp
```

Start the app before Claude Code. If the server was down when the session started, reconnect it
with `/mcp`.

- The triage prompt is `/mcp__jobhuntr__triage_new` (optional arguments: `limit`, `autoapply`).
- You can @-mention the fixed resources: `@jobhuntr:profile://me`, `@jobhuntr:sources://status`.
  `job://{id}` is a template and can't be @-mentioned; ask for `get_job` instead.

### Claude Desktop

Desktop can't connect to a local HTTP MCP server directly, so it goes through the
[`mcp-remote`](https://www.npmjs.com/package/mcp-remote) stdio bridge. Edit
`~/Library/Application Support/Claude/claude_desktop_config.json`:

```json
{
  "mcpServers": {
    "jobhuntr": {
      "command": "/absolute/path/to/node-24/bin/npx",
      "args": ["-y", "mcp-remote", "http://127.0.0.1:8080/mcp"],
      "env": { "PATH": "/absolute/path/to/node-24/bin:/usr/local/bin:/usr/bin:/bin" }
    }
  }
}
```

**Set `env.PATH` explicitly.** Desktop builds its PATH from every installed nvm Node version,
oldest first. `npx` starts with `#!/usr/bin/env node`, so it can end up on an old Node and fail with
`Cannot find module 'node:path'`. Put a Node 18+ `bin` directory first. To find one:
`mise where node` (then append `/bin`), or `dirname "$(nvm which 24)"`.

Restart Desktop after editing. In Desktop:
- The prompt is under **+ → Plugins** (`triage_new`). It's attached as a file, so send it with a short message such as "go".
- The fixed resources are under **+ → Plugins → Files**.

## Using it

| Tool | Kind | What it does |
|---|---|---|
| `refresh_sources` | trigger | Starts an ingestion run, for all sources or the ones named. `wait: true` keeps the call open, streams progress and returns the run summary. Otherwise it returns a `run_id` straight away. |
| `get_run` | read | A run's status and per-source counts and errors |
| `search_jobs` | read | Search by text, skills, engagement, work mode, eligibility country, minimum rate, status and recency. Defaults come from your profile and are echoed back in `applied_filters`. Paged with `next_cursor`. |
| `get_job` | read | Every extracted field, the source links, the status history and the (truncated) description |
| `set_job_status` | write | Set NEW / SHORTLISTED / APPLIED / IN_PROCESS / OFFER / REJECTED / DISMISSED on up to 50 ids, with an optional note |

Resources: `profile://me`, `sources://status`, `job://{id}`.

A typical session:

1. "Refresh the sources and wait for it." This calls `refresh_sources` with `wait: true`. The schedule also runs every 6 hours.
   The first run fills the store from scratch. With a fresh HN thread (about 450 comments) it takes
   10–15 minutes and costs well under $1. Later runs skip unchanged documents and finish quickly.
   Claude Code moves a tool call that runs longer than 2 minutes to the background, so for the first
   run it's simpler to start it without waiting and check `get_run`.
2. `/mcp__jobhuntr__triage_new` (Code) or the `triage_new` prompt (Desktop). Claude reviews NEW jobs against your profile and proposes SHORTLIST, LEAVE or DISMISS in a table. Statuses change only after you confirm, unless `autoapply` is set.
3. "Show my shortlisted jobs" or "find Kafka contracts posted this week paying over $600/day" uses `search_jobs`.

Remotive asks API users to fetch at most 4 times a day and to credit it as the source. The
connector spaces its requests and skips Remotive if it was fetched in the last 5 hours. We Work
Remotely, Jobicy and Himalayas ask for attribution too: every posting keeps its link back to the
original listing.

## Evals

Extraction turns a raw posting into the structured record that search and triage rely on. It's the
one step that depends on an LLM, so it has an eval, `ExtractionEvalTest`, which does two jobs:

- **Regression gate.** Changing the prompt, the model or the extraction code can quietly make
  results worse. The eval runs the extractor over a golden dataset and fails if accuracy drops
  below the pass marks.
- **Model selection.** It compares models on this task, with this prompt, at what they actually
  cost, instead of relying on general leaderboards or list prices. It's how the default model was
  chosen (see [Choosing a model](#choosing-a-model)).

**Dataset.** `src/test/resources/eval/extraction/` has 43 real postings: 15 HN comments (including 2
that aren't jobs), 9 Remotive listings, 8 JobServe RSS items, 6 from We Work Remotely, 3 from Jobicy
and 2 from Himalayas. Some of the newer ones state their location only in a feed field (e.g. a
Mozilla contract whose text never mentions the UK), which tests that feed fields reach the model. The ground truth is in
`labels.json`, labelled by hand. Where a posting is ambiguous, a field lists every acceptable
answer (e.g. a post that never says "contract" or "permanent" accepts `PERMANENT` or `UNKNOWN`).
A field with no label isn't scored.

**Scoring.** Matching is deterministic, field by field: `is_job`, `engagement`, `work_mode`,
`remote_scope` (only when remote), allowed regions (at least one expected region present, UK
treated as GB) and rate (currency, period, and amount within ±1%). It doesn't use an LLM as judge:
every field is an enum, a country code or a number, so exact matching is cheaper, repeatable and
stricter. The report also records parse failures, retries, tokens, time, and **cost per 1000
postings**: tokens actually used × OpenRouter's list price, fetched from its public model list.
Calls that failed before reaching the model are left out of the average, so an unreliable model
doesn't look cheaper.

**Pass marks.** Parse failures ≤ 5%, because a posting that can't be parsed is lost to search.
`is_job` ≥ 95%, because it decides whether a posting is kept at all. Every other field ≥ 90%. On
43 documents, that's at most two `is_job` misses and about four misses per other field.
`ExtractionEvalScoringTest` covers the scorer, the pass marks and the cost column without calling a
model, so it runs in the normal build.

**Running it.** It makes paid OpenRouter calls (a cent or two per model for the cheap ones) and
needs Docker, so it runs only when asked:

```sh
./mvnw test -Dtest=ExtractionEvalTest -Deval=true                       # the configured model
./mvnw test -Dtest=ExtractionEvalTest -Deval=true -Deval.gate=false \
  -Deval.models=google/gemma-4-26b-a4b-it,mistralai/mistral-small-3.2-24b-instruct   # compare, report only
```

It writes `target/eval/report.md` (a table per model plus every miss) and the raw output for each
document. Run it after changing the prompt (`LlmExtractor.PROMPT_VERSION`) or the model. Each model
must be allowed by your OpenRouter guardrails (see [OpenRouter guardrails](#openrouter-guardrails)).

### Choosing a model

In December 2026 the eval compared 16 models on OpenRouter, with prompt `extract-v2` and the
first 32 postings. The two
finalists were run four or five times each to check the results held up. Models that passed:

| model | parse fail | field misses | $ / 1000 postings | avg s | notes |
|---|---|---|---|---|---|
| **google/gemma-4-26b-a4b-it** (default) | 0/32 | 1 | **0.28** | **1.7** | identical results in all 5 runs |
| mistralai/mistral-small-3.2-24b-instruct | 0/32 | 0–1 | 0.22 | 6–10 | fallback: cheapest consistent pass, but slower |
| inclusionai/ling-3.0-flash | 0/32 | 1 | 0.14 | 6.4 | promotional price; its miss dropped a real job (`is_job`) |
| openai/gpt-oss-20b | 1/32 | 1 | 0.26 | 13.3 | reasons at length; one answer cut off |
| deepseek/deepseek-v4.1-flash-1017 | 0/32 | 0 | 0.42 | 6.5 | most accurate, but writes long answers |
| openai/gpt-6-luna | 0/32 | 2 | 0.52 | 5.7 | both misses on one eligibility question |
| anthropic/claude-haiku-5.5 (previous default) | 0/32 | 1 | 0.84 | 4.8 | |

Gemma 4 26B replaced Haiku as the default. It's as accurate, **3× cheaper and nearly 3× faster**,
and its answers are short (about 270 output tokens vs Haiku's 1000). Its one miss was the same
posting every time: "Remote with occasional travel", which it read as `HYBRID` while the label says
`REMOTE`. The label was left alone rather than changed to suit the winning model. The spec already
says occasional travel is remote, so prompt `extract-v3` spells that out (in-person days at most
about monthly count as REMOTE).

**Latest results** (prompt `extract-v4`, all 43 postings): Gemma 4 26B scored **0 misses in both
runs**, at about $0.34 per 1000 postings. Mistral Small 3.2 also passed (4 misses).

Models that failed, and why:

| model | $ / 1000 | why it failed |
|---|---|---|
| nvidia/nemotron-3.5-lightning | 1.12 | 18/32 answers cut off: it reasons for about 6,700 tokens per posting, so it costs **more** than Haiku despite a lower list price |
| qwen/qwen3.7-flash | 0.70 | 4/32 cut off for the same reason; 41 s per posting |
| inference-net/schematron-v2-turbo | 0.19 | 16/32 answers used values outside the schema |
| upstage/solar-mini-4-5 | 0.12 | 7/32 rejected by validation (invalid currency codes, rates with no period) |
| qwen/qwen4-35b-a3b | 0.19 | 2/32 parse failures (6%); every field it did return was right |
| mistralai/mistral-nemo | 0.08 | `engagement` 15/27 |
| google/gemma-3-4b-it | 0.17 | `engagement` 19/27, `rate` 23/28 |
| meta-llama/llama-3.1-8b-instruct | 0.14 | `remote_scope` 10/13; fastest tested (0.7 s) |
| thinkingmachines/inkling-2-mini | 0.66 | 2/32 connection errors; accurate otherwise, but no cheaper than Luna |
| google/gemma-4-26b-a4b-it:free | — | 32/32 rate-limited (`429 free-models-per-min`) |

What the comparison showed:

- **List price isn't cost.** Models that reason before answering can write up to 25× as many tokens as
  the answer needs. That's why the report works out cost from tokens actually used.
- **Watch the output limit.** Reasoning models run out of output tokens and return nothing. The
  eval caught this for Haiku too: one long posting needed about 2,160 tokens and hit the old
  1,500 limit on both attempts. The limit is now 4,000, and a cut-off answer is reported as such.
- **Validation turns bad answers into visible failures.** Several cheap models returned
  well-formed JSON with invalid values. The extractor's checks and retry reject these rather than
  storing wrong data, and the eval counts them.
- **Free tiers don't fit batch work.** Extraction runs many postings at once, and free endpoints
  allow only a few requests a minute.
- **The eval caught a real eligibility bug in a feed.** We Work Remotely's `region` field says
  "Anywhere in the World" even on postings that say "US based applicants only", so `extract-v3`
  takes eligibility from the job text and uses that field only as a fallback.
- **...and then a second one, in production data.** After re-extracting with `extract-v3`, 19 of 45
  WWR postings were marked worldwide, most wrongly. WWR states each posting's location in a
  `country` field and a "Headquarters: Remote - United States" line, and the model was reading the
  latter as the company's office. `extract-v4` says so explicitly, and three such postings joined
  the eval. Even then, Gemma marked GitLab's posting worldwide in one run of two, because of the
  company-wide line "we hire in countries around the world". So the `country` field is now
  enforced in code. Its flag emojis encode the ISO code directly. When a model is unreliable on a
  rule that's cheap to check, check it in code.
- **32 postings is a small sample.** A difference of one miss is within noise, so the finalists
  were run several times, and the choice rests on consistency and cost as much as on accuracy.

An earlier comparison (2026-12-11, prompt `extract-v1`; design D4) chose Haiku over Claude Sonnet
5.5, which was no more accurate at about 12 times the cost.

**Not yet covered:** relevance of `search_jobs` results and the quality of triage suggestions.
Both depend on the user's profile and judgement, so they need a different kind of dataset.

## Design

Current specs, one per capability: `openspec/specs/`. The design decisions and model-selection eval
results (called "spike 2" there) for
the first version are in the archived change, `openspec/changes/archive/2026-12-14-remote-contract-search-mvp/`.
