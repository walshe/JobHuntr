# AGENTS.md

Context for AI coding assistants (Claude Code, Codex, Cursor, Copilot, Gemini CLI, …) working in
this repo. `CLAUDE.md` imports this file, so keep the shared guidance here.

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
- **MCP:** streamable HTTP on `127.0.0.1:8080/mcp`, with no authentication, so it is loopback only.
  Claude Desktop connects through `mcp-remote`. Tools are grouped read / write / trigger so they can
  map onto OAuth scopes.
- **Domain:** "remote" usually comes with eligibility limits (regions, timezones). Remote scope,
  allowed regions, timezone overlap, engagement type and the USD-normalised day rate are
  first-class fields.

Code lives under `src/main/java/dev/jobhuntr/`, one package per area: `ingestion`, `extraction`,
`normalise`, `embedding`, `store`, `profile`, `mcp`, `domain`.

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
- `openspec/config.yaml` has the project context and the authoring rules:
  - Proposals always include a Non-goals / Deferred section.
  - MCP tool requirements state parameters, defaults and return shape.
  - In tasks, risk-reducing spikes come before feature work.

Flow: propose → implement the tasks group by group, ticking checkboxes in `tasks.md` → archive
(merge the deltas into `openspec/specs/` and move the change to `archive/`). Claude Code has
wrappers for these steps in `.claude/skills/` and `.claude/commands/opsx/`. Other tools can follow
the same steps by hand or with the `openspec` CLI.

**Current work in progress:** `mcp-oauth` (optional OAuth 2.1 for the MCP endpoint, with login
delegated to GitHub and an allowlist of GitHub IDs). It is on branch `feat/mcp-oauth`. Resume from
`openspec/changes/mcp-oauth/spike-notes.md` and `tasks.md` on that branch.

## Commands

```sh
docker compose up -d           # Postgres + pgvector on 127.0.0.1:5433
cp .env.example .env           # then fill in OPENROUTER_API_KEY etc. (mise loads .env)
./mvnw spring-boot:run         # app + MCP endpoint
./mvnw test                    # all tests; needs Docker (Testcontainers)

# Extraction eval: makes paid OpenRouter calls, so run it only when asked or after
# changing the extraction prompt (LlmExtractor.PROMPT_VERSION) or the model.
./mvnw test -Dtest=ExtractionEvalTest -Deval=true
```

The toolchain is pinned in `mise.toml` (Java 21, Node for `mcp-remote`).

## Git workflow

- One branch per OpenSpec task group or piece of work (`feat/…`, `fix/…`, `docs/…`, `chore/…`),
  branched from an up-to-date `main`. Each branch ends green and goes to `main` through a pull
  request on GitHub. Don't merge PRs yourself unless asked.
- Commit or push only when the user asks.

## Privacy rules (the repo is public)

- **Never commit** `.env`, `profile.yaml` (the personal candidate profile) or any feed URL that
  carries a token (e.g. JobServe RSS URLs). These are gitignored. Keep them that way.
- **Anonymise new test fixtures and eval data** before committing: no recruiter names, personal
  emails or phone numbers. Use the existing style: "Recruiter A", "Recruiter B", … and
  `example.com` addresses.
- Never push local backup branches (e.g. `backup/*`) to `origin`.
