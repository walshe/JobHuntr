## 1. Verify (spike: check facts before editing)

- [x] 1.1 Inventory context files, notes (tracked, untracked, ignored), and decision comments
- [x] 1.2 Check every command and claim in the existing `AGENTS.md` against the code (PROMPT_VERSION, bind address, gated tests, eval flags)
- [x] 1.3 List conflicts between notes, config and code (`openspec/config.yaml`: default model, "security deferred")
- [x] 1.4 Get the user's OK on the planned edits and the privacy exclusions

## 2. Edit AGENTS.md

- [x] 2.1 Commands: add `LiveIngestionCheck` (`-Dlive=true`, `-Dlive.sources`, cost note) and the eval options (`-Deval.models`, `-Deval.gate=false`, report in `target/eval/`)
- [x] 2.2 Add a "Conventions and gotchas" section (PROMPT_VERSION bump → re-extraction, loopback-only `/mcp`, `SourceConnector` boundary, "design D<n>" citations, `./mvnw` + Docker)
- [x] 2.3 "Where the decisions are": list the archived changes with design.md files
- [x] 2.4 Rename the privacy section to "Privacy / do-not-commit rules"
- [x] 2.5 Confirm `CLAUDE.md` is exactly `@AGENTS.md`

## 3. Check and commit

- [x] 3.1 Privacy check of `AGENTS.md` (emails, private remote name, tokens, IDs, recruiter names)
- [x] 3.2 Commit only `AGENTS.md` and `CLAUDE.md` on `docs/agents-md` (already branched from the current `main`)
- [x] 3.3 Ask the user before pushing; pushing updates the open PR #4
