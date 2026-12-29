## 1. Matching

- [x] 1.1 `MatchKey`: normalise company, title (category tag, gender markers, punctuation, case) and description; build the key (company form, or no-company form with a description hash). Unit tests from real-looking titles: "(IT) AI Architect (m/w/d)" = "AI Architect (m/f/d)", different companies differ, no-company postings match only with the same description
- [x] 1.2 Check the rule on the current data (counts per group, a sample of no-company groups) before wiring it in; record the numbers, not the postings, in this file

  Result (2026-12-28, 1,099 postings, after the review fixes): 86 duplicate groups, 169 copies, so 930
  jobs after linking (the first version of the rule gave 87 and 170). Largest
  groups 28, 14, 11, 8, 8, 8. All groups are within one source. Only 1 no-company group matches (same
  description); 19 no-company titles stay apart because their descriptions differ, as intended. 1 group
  has a status other than NEW, mixed with NEW copies. Of 86 company groups, 11 have identical text
  and 75 differ: mostly a city or salary line added, or the same company reposting the role, reworded,
  in a later monthly thread. One doubtful group (a generic "Software Engineer" title where one member
  looks like another listing) is the risk named in the design, and its listings stay visible. The
  title-only count in the proposal (233) was higher because it ignored engagement and merged postings
  without a company.

## 2. Storage

- [x] 2.1 Flyway V2: `job_posting.duplicate_of` (references job_posting, nullable) and `match_key` (indexed)
- [x] 2.2 `PostingStore.upsert`: compute the key and regroup it (triaged posting, else earliest first seen, is the job); on re-extraction with a changed key, regroup the old key too
- [x] 2.3 One-off backfill at startup, recorded so it runs once: keys for every posting, groups linked, the job being the posting with a non-NEW status (latest change) or else the earliest first seen
- [x] 2.4 Tests (Testcontainers): copies linked on insert, no-company rule, re-extraction relink, backfill picks the job with a status

  Backfill tried on a throwaway copy of the real database (2026-12-28): 1,099 postings keyed, 169 linked
  as copies of 86 jobs (930 jobs), no copies of copies, no triaged posting made a copy; about 6 s, once.
  A second run found nothing to do.

## 3. Reading and status

- [x] 3.1 Query and `search_jobs`: jobs only; `listings` = 1 + copies
- [x] 3.2 `get_job`: a copy's id returns the job; listings of the job and its copies, the job first
- [x] 3.3 `set_job_status` and `prepare_application`: a copy's id acts on its job and is reported as given
- [x] 3.4 Tests through the tools: search shows one job with its listings, copy ids resolve, a repost of a dismissed job stays hidden
- [x] 3.5 Review fixes: a leaving copy drops its inherited status; closed listings stay in the group but are never the job of a live one; history of all postings; one lock order; startup repair of earlier links. Tests for each
- [x] 3.6 Second review: the repair keeps a decision made on a copy; a closed listing that becomes another job takes its decision along; a rebuilt pack's folder is named after the job. Tests for each

## 4. Finish

- [x] 4.1 Run on the real data: restart, check that the backfill linked the groups and that search no longer repeats jobs

  Result (2026-12-29): 1,099 postings keyed, 169 linked, 930 jobs; no copies of copies, and every copy has
  its job's status. All statuses and status events kept. Search shows each job once, and a copy's id
  returns its job.
- [x] 4.2 README ("How it works" / search) note on duplicates; `openspec validate duplicate-postings`; full suite green
- [x] 4.3 AGENTS.md "Current work in progress" line
