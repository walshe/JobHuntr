## Context

Stock-taking on 2026-12-18 (branch `docs/agents-md`, up to date with `origin/main` at `788984a`):

- **AI context files:** `AGENTS.md` and `CLAUDE.md` (`@AGENTS.md`) are already committed (`9b51458`)
  and in open PR #4. There is no `GEMINI.md`, `.cursorrules`, `.cursor/rules/` or
  `.github/copilot-instructions.md`.
- **Committed docs:** `README.md`, plus `openspec/config.yaml`, 5 specs (`candidate-profile`,
  `job-store`, `mcp-surface`, `posting-extraction`, `source-ingestion`), 1 active change
  (`mcp-oauth`) and 4 archived changes. There is no `docs/`, `CONTRIBUTING` or `CHANGELOG`.
- **Developer notes:** the only one is `openspec/changes/mcp-oauth/spike-notes.md`. It is tracked,
  but only on branch `feat/mcp-oauth` (commit `46eb6da`), not on `main`. There are no untracked
  notes. The ignored files (`.env`, `profile.yaml`, `.claude/settings.local.json`, `.idea/`,
  `target/`) are secrets, personal data or build output, not notes.
- **Code comments:** there are no `NOTE:`, `DECISION`, `WHY:`, `HACK`, `FIXME` or `TODO` markers in
  `src/`. Decisions are cited as "design D<n>" and point back to the archived design.md files.
- **Outside the repo:** an assistant's memory notes hold the git workflow, the anonymisation rule
  that came with going public, and the `mcp-oauth` resume point and its decisions. Everything
  shared from them is either already in `AGENTS.md` or in `mcp-oauth/design.md` (D7: GitHub login
  with an ID allowlist).
- The repo `walshe/JobHuntr` is **PUBLIC**. Its pre-anonymisation history lives in a separate
  private remote.

## Goals / Non-Goals

**Goals:**
- One accurate, short `AGENTS.md` that every assistant reads, with every command and claim checked
  against the code.
- Cover the gaps: gated commands, a gotchas section, and pointers to all design records.

**Non-Goals:**
- Restating specs or README content.
- Fixing the stale `openspec/config.yaml` context. That gets reported separately.

## Decisions

- **D1. Edit the existing `AGENTS.md` rather than rewrite it.** Its facts check out: stack, bind
  address, `PROMPT_VERSION`, eval command, WIP pointer and privacy rules. A rewrite would only churn
  the open PR. *Alternative:* start over from the template. Rejected because it adds nothing.
- **D2. Gotchas come from verified sources only:**
  - Changing the prompt or model means bumping `LlmExtractor.PROMPT_VERSION` (now `extract-v4`);
    `extractor_version` then triggers re-extraction.
  - `/mcp` has no auth, so the server stays bound to `127.0.0.1`.
  - Use the `./mvnw` wrapper; Docker is needed for any test.
  - New sources go behind the `SourceConnector` interface. Connectors don't touch storage.
  - Design records are cited in code as "design D<n>".
- **D3. Don't copy the spike's progress into `AGENTS.md`.** It goes stale fast, and it is tracked on
  `feat/mcp-oauth`. Point to it instead, as the file already does.
- **D4. Leave Claude-only workflow out of `AGENTS.md`:** the `/code-review` step and the memory
  files. `CLAUDE.md` stays `@AGENTS.md` only. Nothing in the assistant's memory is
  Claude-specific *and* worth sharing.
- **D5. Privacy:** don't name the private remote or repo, any personal email, the GitHub numeric
  ID, any client or recruiter names, or any feed tokens.

## Risks / Trade-offs

- [`AGENTS.md` drifts from the code] → Keep it to pointers and stable rules. Update it in the same
  PR as any change to the commands or workflow.
- [The WIP pointer goes stale once `mcp-oauth` is archived] → The archive step updates or removes
  that line.

## Open Questions

- Should `openspec/config.yaml`'s context be corrected (default model, security status)? That would
  be a separate small change.
- Should this change folder be committed alongside `AGENTS.md`? Per the user's instructions, the
  default is no.
