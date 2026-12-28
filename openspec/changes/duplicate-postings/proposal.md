## Why

The same job is often stored many times. In the current data there are 106 groups of duplicates: 339
postings where 106 would do (233 extra, about 22% of all postings). Almost all come from one source
listing a job repeatedly: JobServe posts one copy per city (one AI Architect role appears 27 times) and
Jobicy reposts (6 copies of one LLM Engineer role). Each copy is triaged separately, search pages fill
with repeats, and dismissing one copy leaves the others NEW, so the job comes back.

The specs already expected this: `search_jobs` rows carry `listings` ("1 in this version") and
`get_job` returns a `listings` list.

## What Changes

- **Copies are linked to one job.** When a posting is stored, it is matched against existing jobs; a
  match becomes a *copy* of that job (`duplicate_of`). Nothing is deleted, and a wrong link can be
  undone.
- **Match rule:** same company and same title (both normalised: case, punctuation, a leading category
  tag such as "(IT)" and gender markers such as "(m/w/d)" ignored) and same engagement type. A posting
  without a company matches only when its description is also the same (normalised whitespace and case),
  since the title alone does not tell different jobs apart (for example "Research Assistant" at many
  universities).
- **One job, many listings.** `search_jobs` returns only jobs (never copies), with `listings` counting
  the job and its copies; `get_job` lists the source links of all of them.
- **Status is the job's.** Status lives on the job: a copy's id given to `get_job`, `set_job_status` or
  `prepare_application` acts on its job. A new copy of a DISMISSED job therefore stays out of search, and
  a copy of a SHORTLISTED job does not need triage.
- **Existing data is linked once** by a migration, using the same rule. In each group the job is the
  posting that already has a status other than NEW (most recent change wins), otherwise the first seen.

## Capabilities

### New Capabilities

### Modified Capabilities
- `job-store`: new requirement "Duplicate postings" (matching, linking, status on the job, copy ids
  resolve to the job); "Filtered and semantic query" returns jobs only.
- `mcp-surface`: `search_jobs` `listings` counts copies; `get_job` lists every listing and resolves a
  copy's id.

## Non-goals / Deferred

- Fuzzy matching (similar titles, embedding similarity): different jobs score 0.93-0.99 on the current
  embeddings, so it would merge jobs that differ. Exact normalised matches only.
- A time window: a job reposted months later is still the same job, and keeps its status. A user who
  wants to reconsider it can change the status.
- Tools to link or unlink by hand.
- Merging postings whose company names differ only by legal suffix ("Ltd", "GmbH"): rare in the data.
- Cross-source preference (which source's link to show first): listings are all shown.

## Impact

- Database: migration V2 adds `job_posting.duplicate_of` and `job_posting.match_key` (indexed), and
  links existing postings.
- `store` (upsert links copies; query excludes them; status and lookups resolve copies),
  `mcp/SearchJobsService`, `mcp/GetJobService`, `pack` (a copy's id builds the job's pack).
- No change to tool parameters; result fields already exist.
