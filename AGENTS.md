# AGENTS.md

Context for AI coding assistants (Claude Code, Codex, Cursor, Copilot, Gemini CLI, …) working in
this repo. `CLAUDE.md` imports this file, so keep the shared guidance here.

**Keep this file current.** When you start or archive an OpenSpec change, or change commands,
conventions, workflow or rules, update the matching section on the same branch.

## What this is

JobHuntr is a personal, single-user tool that finds remote contract and freelance roles worldwide
and exposes them to Claude Code and Claude Desktop over MCP. It runs locally. The MCP surface
(tools, resources, prompts) is the main focus of the project. See `README.md` for setup, usage,
architecture diagrams and the eval.

- **Stack:** Java 21, Spring Boot, Spring AI, Postgres + pgvector (docker-compose), Flyway, plain
  JDBC. Tests use JUnit, AssertJ and Testcontainers.
- **LLM extraction:** OpenRouter via the Spring AI OpenAI starter. The model can be swapped
  (`JOBHUNTR_EXTRACTION_MODEL`). The default was chosen with the extraction eval.
- **Embeddings:** local (ONNX all-MiniLM-L6-v2, in process), with no API call.
- **Architecture:** ingest broadly from sources (prefer APIs and feeds to scraping). Store the raw
  documents (bronze), then LLM-extract them into a normalised `job_posting` table (silver), and
  filter at query time. Raw documents are kept so extraction can be re-run when the prompt or model
  changes (content-hash cache, `extractor_version`).
- **MCP:** streamable HTTP on `127.0.0.1:8080/mcp`, loopback only. No authentication by default;
  optional OAuth 2.1 (`JOBHUNTR_MCP_AUTH=true`) with a separate authorization server in `auth-server/`
  that delegates login to GitHub and allows only listed GitHub IDs.
  Claude Desktop connects through `mcp-remote`. Tools are grouped read / write / trigger so they can
  map onto OAuth scopes.
- **Domain:** "remote" usually comes with eligibility limits (regions, timezones). Remote scope,
  allowed regions, timezone overlap, engagement type and the USD-normalised day rate are
  first-class fields.

Code lives under `src/main/java/dev/jobhuntr/`, one package per area: `ingestion`, `extraction`,
`normalise`, `embedding`, `store`, `profile`, `pack` (application packs), `mcp`, `security`,
`domain`.

## Where the decisions are: OpenSpec

This project is spec-driven with [OpenSpec](https://github.com/Fission-AI/OpenSpec). **Read the
relevant spec before changing behaviour.**

- `openspec/specs/<capability>/spec.md` describes the current behaviour of each capability.
- `openspec/changes/<name>/` holds changes in progress: `proposal.md` (why and what, non-goals),
  `design.md` (decisions and alternatives), `specs/` (spec deltas), `tasks.md` (checklist). Some
  also have spike notes.
- `openspec/changes/archive/<date>-<name>/` holds finished changes. Their `design.md` files record
  *why* things are the way they are, including the options that were rejected. The MVP's design and
  the model-selection results ("spike 2") are in `archive/2026-12-14-remote-contract-search-mvp/`.
  The others: `2026-12-14-get-run-live-progress`, `2026-12-17-rss-full-item-content`,
  `2026-12-17-wwr-location-and-unknown-enums`, `2026-12-18-agents-md-context`,
  `2026-12-26-mcp-oauth` (OAuth for `/mcp`; its `spike-notes.md` records what Claude Code and
  `mcp-remote` actually do), `2026-12-28-application-pack` (application packs; its `spike-notes.md`
  covers the headline edit and LibreOffice PDFs), `2026-12-28-llm-key-errors` (which LLM failures
  stop a run) and `2026-12-29-duplicate-postings` (linking copies of one job). Code
  comments cite these as "design D<n>".
- `openspec/config.yaml` has the project context and the authoring rules:
  - Proposals always include a Non-goals / Deferred section.
  - MCP tool requirements state parameters, defaults and return shape.
  - In tasks, risk-reducing spikes come before feature work.

Flow: propose → implement the tasks group by group, ticking checkboxes in `tasks.md` → archive
(merge the deltas into `openspec/specs/` and move the change to `archive/`). Claude Code has
wrappers for these steps in `.claude/skills/` and `.claude/commands/opsx/`. Other tools can follow
the same steps by hand or with the `openspec` CLI.

**Current work in progress:** `max-posting-age` (`max_posting_age_days` in `profile.yaml`: searches leave out
unreviewed jobs posted longer ago), `getwork-source` (new source: remote jobs from the getwork.dev JSON API for a
list of places; merged, to be archived, in `openspec/changes/getwork-source/`) and `also-eligible-countries`
(`also_eligible_for` in `profile.yaml`: searches also keep postings open to these countries; merged, to be archived). Recently archived: `fit-scoring` (**not built**: an LLM
rating jobs against the profile did not rank them well enough; see its `design.md` before trying again),
`duplicate-postings` (the same job listed many
times, e.g. once per city, is linked to one job: `duplicate_of`, `match_key`; search shows each job once
with its listings, and the status is the job's; linking and status changes take one lock, before any
posting row: `PostingStore.lock`), `application-pack` (application packs on
shortlisting: package `pack`, tool `prepare_application`) and `llm-key-errors` (a rejected key or no
credits stops extraction for the run with one clear message; `extraction/LlmFailure`). The user's CVs
and profile snapshot are personal: they live outside the repo, and nothing from them may be committed.
The app only reads the CVs; never add code that writes next to them (application-pack design D7a).

## Commands

```sh
docker compose up -d           # Postgres + pgvector on 127.0.0.1:5433
cp .env.example .env           # then fill in OPENROUTER_API_KEY etc. (mise loads .env)
./mvnw spring-boot:run         # app + MCP endpoint
./mvnw test                    # all tests; needs Docker (Testcontainers)

# Extraction eval: makes paid OpenRouter calls, so run it only when asked or after
# changing the extraction prompt (LlmExtractor.PROMPT_VERSION) or the model.
# Report and per-document JSON go to target/eval/.
./mvnw test -Dtest=ExtractionEvalTest -Deval=true
./mvnw test -Dtest=ExtractionEvalTest -Deval=true -Deval.models=a/b,c/d -Deval.gate=false  # compare, don't fail

# Live ingestion into a throwaway DB: hits the real sources, and also extracts (paid, about
# $0.8 per 1000 documents) when OPENROUTER_API_KEY is set. Run only when asked.
./mvnw test -Dtest=LiveIngestionCheck -Dlive=true [-Dlive.sources=jobserve]
```

Optional OAuth authorization server for `/mcp` (archived change `2026-12-26-mcp-oauth`; README section
"Optional: OAuth for MCP"): a separate Maven project
in `auth-server/` (package `dev.jobhuntr.authserver`), run with the root wrapper. It needs
`JOBHUNTR_GITHUB_CLIENT_ID`, `JOBHUNTR_GITHUB_CLIENT_SECRET` and `JOBHUNTR_ALLOWED_GITHUB_IDS` in `.env`.

```sh
./mvnw -f auth-server/pom.xml spring-boot:run   # 127.0.0.1:9000; tables in schema authserver
./mvnw -f auth-server/pom.xml test              # its own tests; needs Docker
```

The toolchain is pinned in `mise.toml` (Java 21, Node for `mcp-remote`).

## Conventions and gotchas

- Use the Maven wrapper (`./mvnw`), not a system Maven. Every test needs Docker running
  (Testcontainers); there is no in-memory database.
- Changing the extraction prompt or model: bump `LlmExtractor.PROMPT_VERSION` and add the new
  `src/main/resources/prompts/<version>.st`. Stored documents are not re-extracted automatically:
  start the app once with `JOBHUNTR_REEXTRACT=true` to requeue those with an outdated
  `extractor_version` (paid LLM calls).
- `/mcp` has no authentication by default, so keep `server.address=127.0.0.1`. Spring Security is on
  the classpath for the optional OAuth mode (`JOBHUNTR_MCP_AUTH`). In the default off
  mode, `security/McpSecurityConfig` permits every request; a new endpoint needs no security changes.
- New job sources implement `ingestion/SourceConnector` (discover, then fetch). Connectors know
  nothing about storage or extraction; the ingestion run stores raw documents and skips unchanged
  ones by content hash.
- Application packs (package `pack`): settings `JOBHUNTR_APPLICATIONS_DIR` (default
  `~/JobHuntr/applications`), `JOBHUNTR_SOFFICE` (LibreOffice, for PDFs) and
  `jobhuntr.packs.requeue-days`; turned on by `cv_variants` in `profile.yaml`. Each pack is a paid
  LLM call. Tests use a throwaway profile and applications folder (`src/test/resources/config/`), so
  that no test builds a real pack: keep it that way.
- Read the matching spec in `openspec/specs/` before changing behaviour, and update it through an
  OpenSpec change rather than editing it directly.

## Git workflow

- One branch per OpenSpec task group or piece of work (`feat/…`, `fix/…`, `docs/…`, `chore/…`),
  branched from an up-to-date `main`. Each branch ends green and goes to `main` through a pull
  request on GitHub. Don't merge PRs yourself unless asked.
- Commit or push only when the user asks.

## Privacy / do-not-commit rules (the repo is public)

- **Never commit** `.env`, `profile.yaml` (the personal candidate profile) or any feed URL that
  carries a token (e.g. JobServe RSS URLs). These are gitignored. Keep them that way.
- **Never commit** the user's CVs, their profile snapshot (`cv_snapshot`) or application packs, nor
  any wording from them. They live outside the repo; examples use fictional people ("Alex Example").
- **Anonymise new test fixtures and eval data** before committing: no recruiter names, personal
  emails or phone numbers. Use the existing style: "Recruiter A", "Recruiter B", … and
  `example.com` addresses.
- Never push local backup branches (e.g. `backup/*`) to `origin`.
