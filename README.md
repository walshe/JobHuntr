# JobHuntr

A local, single-user service that collects remote job postings (contract, freelance and, if you
want them, permanent), extracts structured facts from them with an LLM (engagement type, remote
eligibility, day rate, skills), stores them in Postgres with pgvector, and exposes search, status
tracking and a triage workflow to Claude over MCP.

Sources: Remotive, the monthly Hacker News "Who is hiring?" thread, We Work Remotely, Jobicy
(remote developer contracts), getwork.dev (remote developer jobs, mostly permanent), and RSS feeds
you configure (e.g. a JobServe saved search; Himalayas is available but off by default).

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
        EXT["Extraction<br/>clean text → LLM → validate → normalise<br/>→ link listings of the same job"]
        EMB["Local embeddings<br/>all-MiniLM-L6-v2 (ONNX)"]
        Q["Search & status<br/>filters + pgvector similarity"]
        PROF["Profile<br/>search defaults, triage criteria"]
        PACK["Application packs (optional)<br/>CV headline + cover note"]
    end

    SCHED --> RUN
    MCP -- "refresh_sources / get_run" --> RUN
    MCP -- "search_jobs / get_job / set_job_status" --> Q
    MCP -- "profile://me, defaults" --> PROF
    MCP -- "prepare_application" --> PACK
    Q -- "job shortlisted" --> PACK
    PROF -. reads .-> YAML[("profile.yaml")]
    PACK -. "reads only" .-> CVS[("your CVs (.docx)<br/>and CV snapshot")]
    PACK -- "CV, cover note, job.md" --> DIR[("~/JobHuntr/applications")]

    RUN -- fetch --> SRC["Remotive API<br/>getwork.dev API<br/>HN 'Who is hiring?' (Algolia)<br/>RSS feeds (JobServe, We Work Remotely,<br/>Jobicy, Himalayas)"]
    RUN --> EXT
    EXT -- "chat completion" --> OR["OpenRouter<br/>(e.g. gemma-4-26b-a4b-it)"]
    PACK -- "chat completion" --> OR
    EXT --> EMB

    RUN -- "raw documents, runs" --> DB[("Postgres + pgvector<br/>(docker compose)")]
    EXT -- "job postings + vectors" --> DB
    Q --> DB
```

### Duplicate postings

Sources often list one job many times, for example once per city. Postings with the same company, title
and engagement type (ignoring case, punctuation and tags such as "(m/w/d)") are linked as one job. Without
a company name, the description has to be the same too.

- Search shows each job once, with `listings` saying how many places it is listed. `get_job` gives every
  link.
- The status belongs to the job: dismiss it once and its other listings, and later reposts, stay hidden.
- Nothing is deleted: each posting keeps its own link and text, and its id still finds the job.

Two different openings with the same company, title and engagement type also count as one job; their links
are all in `get_job`. Postings stored by an older version are linked the first time the app starts.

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
        J->>S: fetch listings (getwork.dev: a list, then each new or changed job)
        J->>D: store raw documents (content hash: unchanged ones are skipped)
        loop each new or changed document
            J->>L: extract structured facts
            L-->>J: JSON (engagement, remote scope, rate, skills, …)
            J->>J: validate, normalise rate to USD/day, embed locally
            J->>D: upsert job posting (NEW), or link it to the job it is another listing of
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
    C->>J: set_job_status(ids, DISMISSED or SHORTLISTED, note)
    J->>D: update status + history
    opt shortlisted, and application packs are set up
        J->>L: draft CV headline + cover note
        L-->>J: draft, checked against your CV facts
        J->>J: write the pack to ~/JobHuntr/applications
    end
```

## Prerequisites

- **Java 21.** Maven comes from the wrapper (`./mvnw`).
- **Docker** (Docker Desktop or similar) for Postgres + pgvector. The tests also use it, through Testcontainers.
- **An OpenRouter API key** for extraction (<https://openrouter.ai/keys>).
- **Node 18+** if you connect from Claude Desktop, which needs the `mcp-remote` bridge.
- **LibreOffice** (optional) for the PDFs in [application packs](#application-packs-optional). Without
  it, packs have the `.docx` only.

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
| `OPENROUTER_API_KEY` | LLM extraction. Without it, ingestion still fetches but documents wait as PENDING and runs report the missing key. If OpenRouter rejects it (expired or revoked key, no credits), the run stops extracting and the source's error says what to fix; the documents stay PENDING and are extracted by the first run after you fix it and restart. |
| `JOBSERVE_JAVA_RSS` | Optional. A personal JobServe RSS feed URL. **Never commit feed URLs**: they carry a personal token. |
| `JOBSERVE_RSS_2` … `JOBSERVE_RSS_8` | Optional. More JobServe saved-search feeds, one per search. Unset ones are ignored, and a job found by several feeds is stored once. |
| `WWR_RSS` | We Work Remotely feed. Defaults to the public back-end programming feed. To turn the source off, set `JOBHUNTR_SOURCES_RSS_WEWORKREMOTELY_ENABLED=false` (setting `WWR_RSS` empty also works with mise, but some IDEs and Docker drop empty variables). |
| `JOBICY_RSS` | Jobicy feed. Defaults to remote developer **contracts**; turn off with `JOBHUNTR_SOURCES_RSS_JOBICY_ENABLED=false`. |
| `HIMALAYAS_RSS` | Himalayas feed, off by default (its feed mixes all job types and can't be filtered). Set it to `https://himalayas.app/jobs/rss` to turn it on. |

getwork.dev is on by default and needs no key. It reads remote jobs in Ireland, the UK, France, Belgium,
the Netherlands, Poland, Israel, the UAE and Hong Kong, in the rest of Europe and worldwide; change `jobhuntr.sources.getwork.*` in `application.properties` (regions, countries, roles,
companies), or turn it off with `JOBHUNTR_SOURCES_GETWORK_ENABLED=false`. Its jobs are mostly permanent, so
they show in default searches only if `engagements` in `profile.yaml` includes `PERMANENT`. The first run
opens about 500 jobs, one a second, and costs roughly $0.40 in LLM calls; later runs open only new and
changed ones.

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
engagement types, work modes, core skills, things to avoid, and free-text notes. If you can also take
jobs open only to another country, list it in `also_eligible_for` (e.g. `[GB]`). To stop seeing old
postings, set `max_posting_age_days` (1 to 60, e.g. `14`); jobs you've already shortlisted or applied to stay.
Search uses the profile for defaults and `/triage_new` uses it for judgement. Edits apply on the next request; there's no need
to restart. If the file is invalid, the error appears in search results and in the `profile://me`
resource, and searches fall back to neutral defaults.

### 4. Run

```sh
./mvnw spring-boot:run
```

The MCP endpoint is `http://127.0.0.1:8080/mcp` (streamable HTTP). By default it has **no
authentication**, so it binds to loopback only. Don't expose it. To require a login, see
[Optional: OAuth for MCP](#optional-oauth-for-mcp).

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

## Optional: OAuth for MCP

Off by default. With it on, `/mcp` answers `401` unless the client presents a token, and clients get
one by logging you in with GitHub. It follows the
[MCP authorization spec](https://modelcontextprotocol.io/specification/2025-06-18/basic/authorization):
Claude Code and `mcp-remote` find the auth server, register themselves and open the browser on
their own. It is still loopback only; this is about doing auth properly, not about hosting.

Two pieces:
- **JobHuntr** checks tokens: signature, issuer, expiry, audience (`http://127.0.0.1:8080/mcp`), and
  per tool the scope it needs. Each MCP session is tied to the user who started it.
- **The auth server** in `auth-server/` (`127.0.0.1:9000`, Spring Authorization Server) registers
  clients, logs you in through GitHub, asks you to approve scopes, and issues tokens. It keeps no
  passwords. Only the numeric GitHub IDs you list may log in.

### Setup

1. Register a GitHub OAuth App and fill in `JOBHUNTR_GITHUB_CLIENT_ID`, `JOBHUNTR_GITHUB_CLIENT_SECRET`
   and `JOBHUNTR_ALLOWED_GITHUB_IDS` in `.env`. The steps are in `.env.example`.
2. Start the auth server, then JobHuntr with the switch on:

   ```sh
   ./mvnw -f auth-server/pom.xml spring-boot:run      # 127.0.0.1:9000, tables in schema authserver
   JOBHUNTR_MCP_AUTH=true ./mvnw spring-boot:run      # or set JOBHUNTR_MCP_AUTH=true in .env
   ```

   JobHuntr logs `MCP authentication: OAuth (issuer http://127.0.0.1:9000)` at startup. Either can
   start first; until the auth server is up, every MCP request gets `401`.
3. Connect as usual (same URLs as above, which must use `127.0.0.1`, not `localhost`: tokens are
   issued for that exact URL):
   - **Claude Code:** `/mcp`, pick **jobhuntr**, then **Authenticate**.
   - **Claude Desktop:** restart it; `mcp-remote` opens the browser by itself.
4. In the browser: log in to GitHub (first time only), then the consent page. **Tick the scopes you
   want.** New scopes start unticked, and only ticked ones are granted.

### Scopes

| Scope | Allows |
|---|---|
| `jobs:read` | `search_jobs`, `get_job`, `get_run`, the resources and the prompt |
| `jobs:write` | `set_job_status`, `prepare_application` |
| `jobs:trigger` | `refresh_sources` |

A tool the token's scopes don't cover returns an error naming the missing scope. To add one later,
**Re-authenticate** in `/mcp` (Desktop: delete `~/.mcp-auth`, which logs `mcp-remote` out of every
server, and restart) and tick it; scopes you
approved before are shown as already granted.

Access tokens last an hour; clients refresh them without asking you, for up to 30 days of disuse.
Both servers can restart without anyone logging in again: clients and tokens are in Postgres, and the
signing key in `~/.cache/jobhuntr/auth-server/jwk.json`.

### How it fits together

| Actor | Role in OAuth terms | What it does here |
|---|---|---|
| You, in a browser | Resource owner | Log in with GitHub and approve the scopes |
| Claude Code, or Claude Desktop via `mcp-remote` | Client | Finds the auth server, registers itself, gets tokens, calls `/mcp` |
| JobHuntr `:8080` | Resource server | Serves `/mcp`; accepts only valid tokens issued for it, and checks scopes per tool |
| auth-server `:9000` | Authorization server | Registers clients, runs the login, issues and refreshes tokens |
| GitHub | Identity provider | Says who you are; the auth server checks your ID against the allowlist |

```mermaid
sequenceDiagram
    autonumber
    actor U as You (browser)
    participant C as Claude Code / mcp-remote
    participant J as JobHuntr :8080
    participant A as auth-server :9000
    participant G as GitHub

    Note over C,A: 1. Discovery: the client finds out where to log in
    C->>J: POST /mcp (no token)
    J-->>C: 401 + WWW-Authenticate: Bearer resource_metadata=…
    C->>J: GET /.well-known/oauth-protected-resource/mcp
    J-->>C: authorization server = :9000, scopes = jobs:read, jobs:write, jobs:trigger
    C->>A: GET /.well-known/oauth-authorization-server
    A-->>C: endpoints, PKCE S256, supported grants

    Note over C,A: 2. Registration (first time only)
    C->>A: POST /oauth2/register (name, loopback redirect URI)
    A-->>C: client_id (public client: no secret)

    Note over U,G: 3. Login and consent, in your browser
    C->>U: open /oauth2/authorize (PKCE challenge, resource = …/mcp, scopes)
    U->>A: GET /oauth2/authorize
    A->>U: redirect to GitHub
    U->>G: log in, authorise the GitHub app
    G-->>A: your GitHub ID (via a code the auth server exchanges with GitHub)
    A->>A: ID on JOBHUNTR_ALLOWED_GITHUB_IDS? If not: refused
    A->>U: consent page: tick the scopes
    U->>A: approve
    A->>U: redirect to the client's loopback URI with a one-time code
    U->>C: the code reaches the client's local listener

    Note over C,A: 4. Token
    C->>A: POST /oauth2/token (code + PKCE verifier)
    A-->>C: access token (JWT, 1 h, aud = …/mcp, sub = github:ID, scopes) + refresh token

    Note over C,J: 5. Calling tools
    C->>J: POST /mcp, Authorization: Bearer + access token
    J->>A: GET JWKS (cached) to verify signatures
    J->>J: signature, issuer, expiry, aud = this server? tool's scope granted?
    J-->>C: tool result, or an error naming the missing scope

    Note over C,A: 6. Refresh, about hourly, no browser
    C->>A: POST /oauth2/token (grant_type=refresh_token)
    A->>A: still on the allowlist? Then rotate: the old refresh token stops working
    A-->>C: new access token + new refresh token
```

Steps 1–4 happen once per client; after that only steps 5 and 6 repeat. The client opens the browser
again only if refreshing fails, for example when the auth server can't reach its database or the
refresh token has gone unused for 30 days. A client may also bind its token to a key it holds
(DPoP): it then sends `Authorization: DPoP <token>` plus a signed proof with each request, and
JobHuntr accepts the token only together with that proof. Neither Claude Code nor `mcp-remote` does
this today.

### Troubleshooting

- **401 on everything:** is the auth server running? Then check the client is using
  `http://127.0.0.1:8080/mcp`. If it still fails, clear the client's stored login: `/mcp` →
  **Clear authentication** (Claude Code), or delete `~/.mcp-auth` (`mcp-remote`).
- **"This token lacks the … scope":** re-authenticate and tick that scope.
- **GitHub login refused:** the auth server logs the refused ID. Add it to
  `JOBHUNTR_ALLOWED_GITHUB_IDS` and restart the auth server.
- **To cut someone off:** remove their ID and restart the auth server. Their client gets no further
  tokens; the current one expires within the hour.
- **The auth server won't start:** it names the missing setting. An empty signing key file is refused
  too: delete it and a new key is made. That doesn't log anyone out: access tokens signed with the old
  key stop working, and clients get new ones with their refresh tokens.
- **To revoke every login at once** (say a token may have leaked): changing the signing key isn't
  enough, since refresh tokens are stored in Postgres rather than signed. Delete the stored
  authorizations instead:

  ```sh
  docker exec jobhuntr-postgres psql -U jobhuntr -d jobhuntr -c 'delete from authserver.oauth2_authorization'
  ```

  Every client must then log in again. Access tokens already issued still work until they expire,
  within the hour.

The decisions behind this, and the client quirks found along the way, are in
`openspec/changes/archive/2026-12-26-mcp-oauth/` (`design.md`, `spike-notes.md`).

## Using it

| Tool | Kind | What it does |
|---|---|---|
| `refresh_sources` | trigger | Starts an ingestion run, for all sources or the ones named. `wait: true` keeps the call open, streams progress and returns the run summary. Otherwise it returns a `run_id` straight away. |
| `get_run` | read | A run's status and per-source counts and errors |
| `search_jobs` | read | Search by text, skills, engagement, work mode, eligibility country, minimum rate, status and recency. Defaults come from your profile and are echoed back in `applied_filters`. Paged with `next_cursor`. |
| `get_job` | read | Every extracted field, the links of all the job's listings, the status history and the (truncated) description |
| `set_job_status` | write | Set NEW / SHORTLISTED / APPLIED / IN_PROCESS / OFFER / REJECTED / DISMISSED on up to 50 ids, with an optional note. Shortlisting queues an [application pack](#application-packs-optional) when packs are on (`packs_queued`). |
| `prepare_application` | write | Build or rebuild a job's application pack now, optionally with another CV variant or your own cover note |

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

## Application packs (optional)

When you shortlist a job, JobHuntr can prepare a folder for applying to it:

- your CV with **only the role in its headline changed** to suit the job (the part before `|`; the
  rest of the CV is untouched), as `.docx` and, with LibreOffice installed, as PDF:
  `<name> CV - <job title>.docx` / `.pdf`;
- `cover-note.md`: a short note (at most about 100 words) drafted by the LLM;
- `job.md`: the posting as it was, and `pack.json`: what was built, why, and any warnings.

Packs go under `~/JobHuntr/applications/<company>-<title>-<job id>/`. Each pack makes one paid
OpenRouter call, occasionally two or three when a draft is retried.

**Your CVs are only read, never changed.** JobHuntr works on a private copy, LibreOffice converts a
private copy, and nothing is written next to your CVs. For the same reason the applications folder may
not contain them.

### Setup

1. In `profile.yaml`, uncomment and fill in `name`, `cv_snapshot` and `cv_variants` (see
   `profile.example.yaml`). Each variant has a `name`, the path to its `.docx`, the `headline` exactly
   as it appears in that `.docx`, and a `description` of the roles it suits. Packs stay off until at
   least one variant has a name, a docx and a headline; `profile://me` shows what's wrong.
2. `cv_snapshot` points to a Markdown file of facts about you, for example a copy of your online CV.
   You prepare it yourself; JobHuntr only reads it. Drafts may only state what it or the profile says.
3. Optional, in `.env`: `JOBHUNTR_APPLICATIONS_DIR` for another folder, `JOBHUNTR_SOFFICE` if
   LibreOffice isn't on the `PATH` or in `/Applications` (it is found there on macOS).

Keep CVs, the snapshot and the packs outside the repo; none of them may be committed.

### How it behaves

- **Which CV:** the variant whose description is most similar to the posting (local embeddings, no
  API call). `prepare_application` with `cv_variant` picks one by name.
- **Layout:** the edited CV is rendered and compared with the unedited one. A role that makes the
  headline wrap or adds a page is redrafted once, shorter, and otherwise dropped: the CV keeps its
  original headline and `pack.json` says why.
- **Your own note:** ask Claude to write the note and save it with `prepare_application` and
  `cover_note`. It is written exactly as given and later rebuilds keep it; delete `cover-note.md` to
  get a drafted one again.
- **Rebuilds** replace the files the previous build made and keep anything else you put in the
  folder. Shortlisting a job that already has a folder changes nothing.
- **Failures** never affect the status change. A build that fails leaves a folder with `job.md` and a
  `pack.json` saying what to fix; then call `prepare_application`. Builds still queued when the app
  stops are queued again at the next start, for jobs shortlisted in the last 7 days
  (`jobhuntr.packs.requeue-days`).

### What the truthfulness check catches, and what it doesn't

Drafts are checked before anything is written. A draft that fails is retried once with the problems
named, and otherwise not used (original headline, no note).

- **Caught:** a known skill (from the skill vocabulary in `normalise`) in the role or note that
  neither the snapshot, the variants' headlines nor your core skills mention, for example "Kubernetes"
  when you never list it. Everyday words that are also skills (Go, Spring, React, Node …) count only
  when capitalised as a name. Also: a role over the length limit or containing `|`, and a note over
  120 words.
- **Not caught:** anything that isn't a known skill: invented employers, years of experience,
  numbers, achievements or job titles. Read the note before you send it.
- **Your own note** goes through the same check, but problems come back as warnings only: it is
  written as given.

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
