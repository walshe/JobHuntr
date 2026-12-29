## Why

Searches check eligibility for one country, the profile's `home_country`. Many remote contracts on
JobServe are marked UK-only, so a user in Ireland who can also take UK contracts never sees them unless
every search is repeated with `eligible_for: GB`, which then hides the EU ones.

## What Changes

- `profile.yaml` gets an optional `also_eligible_for`: a list of ISO country codes besides `home_country`.
- `search_jobs` without `eligible_for` keeps postings open to any of these countries, and
  `applied_filters` lists them. With no `also_eligible_for`, nothing changes.
- The triage prompt treats a posting open only to one of these countries as eligible.

## Capabilities

### New Capabilities

### Modified Capabilities
- `candidate-profile`: the new field and its place in the search defaults.
- `job-store`: eligibility for several countries.
- `mcp-surface`: the default and the echo of `eligible_for` in `search_jobs`.

## Non-goals / Deferred

- Several countries in the `eligible_for` argument: one country per call is enough to override.
- Judging right to work, tax status (IR35) or "must live in the UK" wording: the user checks those.
- Different work modes or rates per country.

## Impact

- `profile/CandidateProfile`, `profile/ProfileService`, `store/JobQuery`, `store/JobSearch`,
  `mcp/SearchJobsService`, `mcp/JobTools` (description), `mcp/TriagePrompt`, `profile.example.yaml`.
- No database change.
