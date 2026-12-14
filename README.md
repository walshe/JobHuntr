# JobHuntr

A local, single-user service that collects remote contract job postings, extracts structured
facts from them with an LLM (engagement type, remote eligibility, day rate, skills), stores them in
Postgres with pgvector, and exposes search, status tracking and a triage workflow to Claude over
MCP.

Sources: Remotive, the monthly Hacker News "Who is hiring?" thread, and RSS feeds you configure
(e.g. a JobServe saved search).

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

`.env` is gitignored. mise loads it automatically. Without mise, export the variables yourself,
e.g. `set -a; . ./.env; set +a`.

Optional settings:

| Variable | Default | Purpose |
|---|---|---|
| `JOBHUNTR_EXTRACTION_MODEL` | `anthropic/claude-haiku-5.5` | OpenRouter model id for extraction |
| `JOBHUNTR_INGESTION_CRON` | `0 0 */6 * * *` | Scheduled ingestion. Set it to `-` to disable. |
| `JOBHUNTR_PROFILE` | `./profile.yaml` | Candidate profile path |
| `JOBHUNTR_EXTRACTION_CONCURRENCY` | `4` | Parallel LLM calls per source |
| `JOBHUNTR_REEXTRACT` | `false` | Set it to `true` for one run after changing the model or prompt, to re-extract stored documents |

#### OpenRouter guardrails

If your OpenRouter workspace has guardrails that allowlist models, the extraction model must be in
the workspace's **Model & provider access** list. Otherwise every call fails with
`404 Model blocked by guardrail`. Changes take about a minute to apply. The default model is
`anthropic/claude-haiku-5.5`. `openai/gpt-6-luna` also works well and costs less (see the spike
results in `openspec/changes/archive/2026-12-14-remote-contract-search-mvp/design.md`, D4).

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
connector spaces its requests and skips Remotive if it was fetched in the last 5 hours.

## Design

Current specs, one per capability: `openspec/specs/`. The design decisions and spike results for
the first version are in the archived change, `openspec/changes/archive/2026-12-14-remote-contract-search-mvp/`.
