## Why

Coding assistants other than Claude Code (Codex, Cursor, Copilot, Gemini CLI) work in this repo with
no idea of its decisions and rules: the OpenSpec workflow, the paid and gated test runs, the
branch-per-group git flow, and the privacy rules that matter now that the repo is public. Some of
those rules so far lived only in one assistant's private memory, outside the repo. A first
`AGENTS.md` is already on branch `docs/agents-md` (commit `9b51458`, open PR #4). This change checks
it against the code and fills the gaps it leaves.

## What Changes

- Keep `AGENTS.md` at the repo root as the single tool-neutral context file, with the sections *What
  this is*, *Where the decisions are*, *Commands*, *Conventions and gotchas*, *Git workflow* and
  *Privacy / do-not-commit rules*.
- Changes to the existing `AGENTS.md`:
  - Add a **Conventions and gotchas** section. It doesn't have one today.
  - Add the gated live ingestion run (`LiveIngestionCheck`, `-Dlive=true`) to Commands, saying that
    it hits the real sources and costs money when `OPENROUTER_API_KEY` is set. Add the eval's
    `-Deval.models` / `-Deval.gate=false` options and its report path (`target/eval/`).
  - Point to the archived `design.md` files for each finished change, not only the MVP's.
  - Rename the privacy section to "Privacy / do-not-commit rules", the section name you asked for.
- Keep `CLAUDE.md` as the single line `@AGENTS.md`. It already is.
- Report one stale fact for you to fix separately: `openspec/config.yaml` says extraction defaults to
  "a cheap Claude model" and that "security is deferred". The code defaults to
  `google/gemma-4-26b-a4b-it`, and `mcp-oauth` is in progress.

## Non-goals / Deferred

- No changes to code, specs, `README.md` or `openspec/config.yaml`. The config.yaml conflict is
  reported, not fixed here.
- No tool-specific mirror files (`GEMINI.md`, `.cursorrules`, `.github/copilot-instructions.md`).
  Those tools read `AGENTS.md`, or can be pointed at it later.
- No copying of committed docs into `AGENTS.md`. It points to them instead.
- No committing of notes files or gitignored files.
- No push and no PR update without the user's say-so.

## Capabilities

### New Capabilities
- `ai-context`: the repo carries one tool-neutral context file for coding assistants. This covers
  what it must contain, what it must not contain, and how the Claude-specific file relates to it.

### Modified Capabilities
(none)

## Impact

- Files: `AGENTS.md` (edited) and `CLAUDE.md` (unchanged), both on branch `docs/agents-md`. Pushing
  that branch updates the already open PR #4.
- No runtime, API or dependency impact.
- This change folder (`openspec/changes/agents-md-context/`) stays local and uncommitted unless the
  user asks, because they asked to commit only `AGENTS.md` and `CLAUDE.md`.
