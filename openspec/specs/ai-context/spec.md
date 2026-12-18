# ai-context Specification

## Purpose
One tool-neutral context file (`AGENTS.md`) that tells any coding assistant the project's decisions,
commands and rules, with `CLAUDE.md` importing it.

## Requirements
### Requirement: Single tool-neutral context file
The repository SHALL have an `AGENTS.md` at its root. It SHALL be the single source of shared guidance
for coding assistants, with the sections: What this is; Where the decisions are; Commands; Conventions
and gotchas; Git workflow; Privacy / do-not-commit rules.

#### Scenario: Assistant opens the repo
- **WHEN** any coding assistant starts work in the repository
- **THEN** `AGENTS.md` exists at the root and contains all six sections

### Requirement: Claude Code imports the shared file
`CLAUDE.md` SHALL import `AGENTS.md` with the line `@AGENTS.md`. Any other content in `CLAUDE.md`
SHALL be Claude-specific only.

#### Scenario: Claude Code loads context
- **WHEN** Claude Code reads `CLAUDE.md`
- **THEN** it loads `AGENTS.md`, and no shared rule is stated only in `CLAUDE.md`

### Requirement: Commands are real and gated runs are flagged
Every command in `AGENTS.md` SHALL exist in the repo as written. Any command that makes paid calls or
reaches live external services SHALL say so and name what it needs (Docker, API keys, system
properties).

#### Scenario: Paid eval listed
- **WHEN** `AGENTS.md` lists `ExtractionEvalTest` or `LiveIngestionCheck`
- **THEN** it states the enabling property (`-Deval=true` / `-Dlive=true`) and that it costs money
  through OpenRouter

### Requirement: Points to decisions instead of copying them
`AGENTS.md` SHALL point to `openspec/specs/`, active changes, and archived `design.md` files by path,
and SHALL name each in-progress change with its branch and the file to resume from. It SHALL NOT copy
spec text or progress that goes stale quickly.

#### Scenario: Work in progress
- **WHEN** an OpenSpec change is active
- **THEN** `AGENTS.md` names it, its branch, and its resume file

### Requirement: No private details in a public repo
Because the repository is public, `AGENTS.md` SHALL NOT contain personal emails, private repo or
remote names, tokens or tokenised URLs, numeric account IDs, or client or recruiter names. It SHALL
list the gitignored personal files that must never be committed.

#### Scenario: Privacy check before commit
- **WHEN** `AGENTS.md` is committed
- **THEN** a search of it for emails, `private`, tokens and recruiter names finds nothing that
  identifies a person or private resource

