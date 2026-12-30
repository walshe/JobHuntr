## Why

Sources keep listing old postings: company job boards return roles opened months ago, and those reach the
store as new jobs. Search cannot filter by posted date, so they fill the results and the user applies to
roles that are probably no longer active.

## What Changes

- `profile.yaml` gets an optional `max_posting_age_days`. Searches leave out unreviewed (NEW) jobs posted
  longer ago than that. Without it, nothing changes.
- `search_jobs` gets the same argument, to override the profile (0 means no limit), and echoes the value
  in `applied_filters`.
- The most either accepts is 60 days.
- A listing renewed by its source with a newer date gets that date, without being extracted again.

## Capabilities

### New Capabilities

### Modified Capabilities
- `candidate-profile`: the new field and its place in the search defaults.
- `job-store`: the posted-since bound.
- `mcp-surface`: the new `search_jobs` argument.
- `source-ingestion`: newer posting dates of unchanged listings.

## Non-goals / Deferred

- Skipping old postings at ingestion, which would also save their extraction cost: the limit could then
  not be raised later without fetching again.
- Dismissing or deleting old jobs automatically.
- Showing the posted date in search rows; `get_job` lists it for each listing.
- Different limits per source.

## Impact

- `profile/CandidateProfile`, `profile/ProfileService`, `store/JobQuery`, `store/JobSearch`,
  `mcp/SearchJobsService`, `mcp/JobTools`, `profile.example.yaml`,
  `ingestion/RawDocumentStore`, `ingestion/ListingRef`, `ingestion/PostedDate`, `store/PostingStore`.
- No database change.
