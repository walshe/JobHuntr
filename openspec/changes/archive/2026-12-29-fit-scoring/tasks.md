## 1. Spike: is the ranking useful? (design D1)

- [x] 1.1 Pick about 20 varied jobs from the default search; the user rates each from 1 to 5. Keep the ratings outside the repo
- [x] 1.2 Draft the prompt and score those jobs with the extraction model and one stronger model; measure the embedding similarity too (paid, a few cents)
- [x] 1.3 Record pairs in the right order, the cost per job and the decision here: LLM, embeddings, or stop

  Result: stop. See "Outcome" in design.md. Groups 2 to 4 were not started.

## 2. Scoring

- [ ] 2.1 Archive `also-eligible-countries` first: both change the `search_jobs` requirement
- [ ] 2.2 Flyway migration for `job_fit`; store with the current, outdated and missing rules
- [ ] 2.3 `FitScorer`: prompt file with version, validation, `LlmFailure` handling; tests with a fake model
- [ ] 2.4 Scoring step after a run, with the setting and the limit; tests

## 3. Search and tools

- [ ] 3.1 `search_jobs`: fit in rows, `min_fit`, sort `fit` with a stable cursor; tests
- [ ] 3.2 `score_jobs` tool, scope and tests
- [ ] 3.3 `triage_new` starts with the best fits and uses the reason as a hint, not a verdict

## 4. Finish

- [ ] 4.1 Score the user's backlog (paid, when the user agrees); record counts and cost
- [ ] 4.2 README (with diagrams) and AGENTS.md; `openspec validate fit-scoring --strict`; full suite green
