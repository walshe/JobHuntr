## 1. Matching

- [ ] 1.1 `MatchKey`: normalise company, title (category tag, gender markers, punctuation, case) and description; build the key (company form, or no-company form with a description hash). Unit tests from real-looking titles: "(IT) AI Architect (m/w/d)" = "AI Architect (m/f/d)", different companies differ, no-company postings match only with the same description
- [ ] 1.2 Check the rule on the current data (counts per group, a sample of no-company groups) before wiring it in; record the numbers, not the postings, in this file

## 2. Storage

- [ ] 2.1 Flyway V2: `job_posting.duplicate_of` (references job_posting, nullable) and `match_key` (indexed)
- [ ] 2.2 `PostingStore.upsert`: compute the key; link to the earliest job with the same key, or become a job; relink on re-extraction when the key changes
- [ ] 2.3 One-off backfill at startup, recorded so it runs once: keys for every posting, groups linked, the job being the posting with a non-NEW status (latest change) or else the earliest first seen
- [ ] 2.4 Tests (Testcontainers): copies linked on insert, no-company rule, re-extraction relink, backfill picks the job with a status

## 3. Reading and status

- [ ] 3.1 Query and `search_jobs`: jobs only; `listings` = 1 + copies
- [ ] 3.2 `get_job`: a copy's id returns the job; listings of the job and its copies, the job first
- [ ] 3.3 `set_job_status` and `prepare_application`: a copy's id acts on its job and is reported as given
- [ ] 3.4 Tests through the tools: search shows one job with its listings, copy ids resolve, a repost of a dismissed job stays hidden

## 4. Finish

- [ ] 4.1 Run on the real data: restart, check that the backfill linked the groups and that search no longer repeats jobs
- [ ] 4.2 README ("How it works" / search) note on duplicates; `openspec validate duplicate-postings`; full suite green
- [ ] 4.3 AGENTS.md "Current work in progress" line
