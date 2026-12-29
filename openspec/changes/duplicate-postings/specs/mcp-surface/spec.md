## MODIFIED Requirements

### Requirement: search_jobs tool
The tool SHALL accept:
- `query` (string, optional): semantic text.
- `skills` (string[], optional): any-of, normalised through the alias table.
- `engagement` (enum[], optional): default profile.engagements.
- `work_modes` (enum[] of REMOTE|HYBRID|ONSITE, optional): default profile.work_modes, else [REMOTE].
- `eligible_for` (ISO country, optional): default profile.home_country.
- `include_unclear` (bool, optional): default true; includes postings whose remote scope is UNCLEAR or whose work mode is UNKNOWN.
- `min_rate_usd_day` (int, optional): default profile.min_rate_usd_day.
- `include_unrated` (bool, optional): default true.
- `status` (enum[], optional): default all statuses except DISMISSED.
- `first_seen_after` (string, optional): ISO-8601 instant, or a duration like "7d", "48h" or "P2W", interpreted relative to now.
- `sort` (enum relevance|newest|rate, optional): default relevance when query is given, otherwise newest.
- `limit` (int 1–50, optional): default 20.
- `cursor` (string, optional).

It SHALL return a JSON object with:
- `applied_filters`: every filter actually applied, including defaults and their origin (argument or profile);
- `results`: rows of {id, title, company, engagement, rate {text, usd_day_est, confidence}, remote {mode, scope, regions, tz}, skills (at most 6), summary, first_seen (date), status, listings (the number of postings of this job: 1 plus its copies whose source still describes a job)};
- `next_cursor` (null when no more results);
- `total_estimate`.

Rows SHALL NOT include the full description.

#### Scenario: Defaults applied and echoed
- **WHEN** search_jobs is called with no arguments and the profile has home_country IE, min_rate_usd_day 500, engagements [CONTRACT, FREELANCE]
- **THEN** applied_filters SHALL show eligible_for IE, min_rate_usd_day 500, engagement [CONTRACT, FREELANCE] and work_modes [REMOTE], each with origin "profile", plus status excluding DISMISSED

#### Scenario: Relative recency
- **WHEN** search_jobs is called with first_seen_after "7d"
- **THEN** only postings first seen within the last 7 days SHALL be returned, and applied_filters SHALL show the resolved absolute instant

#### Scenario: Invalid limit
- **WHEN** search_jobs is called with limit 500
- **THEN** the result SHALL be an isError result stating the allowed range 1–50

#### Scenario: Job with copies
- **WHEN** a job has two copies and matches the search
- **THEN** it SHALL appear once with listings 3

### Requirement: get_job tool
The tool SHALL accept `id` (required) and `description_chars` (int, optional, default 4000) and SHALL return the full posting fields, the description truncated to description_chars (with a truncation flag), listings [{source, url, posted_at}] of the job and each of its copies whose source still describes a job (the job first), status history [{status, note, at}], and extraction {model, version, warnings}. Given a copy's id, it SHALL return the job.

#### Scenario: Truncated description
- **WHEN** get_job is called for a posting with a 10,000-character description and default description_chars
- **THEN** the description SHALL be 4000 characters and truncated SHALL be true

#### Scenario: Copy id
- **WHEN** get_job is called with the id of a copy
- **THEN** it SHALL return the copy's job, whose listings include the copy's link
