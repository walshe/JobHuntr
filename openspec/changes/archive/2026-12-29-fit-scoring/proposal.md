## Why

With permanent roles and getwork.dev added, the default search returns about 300 jobs, newest first. The
good ones are spread through the list. `triage_new` judges at most 50 at a time and keeps no ranking.

## What Changes

- An LLM gives each job that passes the user's default search a fit from 1 to 5 against the profile, with a
  one-line reason. The result is stored.
- `search_jobs` shows the fit, and can sort by it and filter on a minimum.
- After a run, new jobs are scored automatically. A new tool `score_jobs` scores the backlog, and re-scores
  after a profile change when the user asks.
- Off by default (`JOBHUNTR_FIT_SCORING`), because each score is a paid call.
- **Built only if a test on about 20 jobs rated by the user shows that the ranking is useful.**

## Capabilities

### New Capabilities
- `fit-scoring`: what is scored, when, against what, and how it is stored.

### Modified Capabilities
- `mcp-surface`: `search_jobs` returns, sorts by and filters on fit; new tool `score_jobs`.

## Non-goals / Deferred

- Changing a job's status from its score. The user, or triage with the user's yes, decides.
- Learning from the user's past decisions.
- Using the full CV snapshot: it would multiply the cost of each call (design D3).
- Scoring jobs outside the default search (dismissed, ineligible, on-site).

## Impact

- New package `fit`, a Flyway migration for one table, `JobQuery`, `JobSearch`, `SearchJobsService`,
  `TriagePrompt`, a new prompt file, README and AGENTS.md.
- Cost, estimated from extraction (about $0.8 per 1000 documents): about $0.25 for 300 jobs, then under
  $0.001 per new job. The spike measures it.
- The profile fields used for scoring are sent to OpenRouter with each job.
