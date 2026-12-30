## MODIFIED Requirements

### Requirement: search_jobs tool
The tool SHALL accept:
- `query` (string, optional): semantic text.
- `skills` (string[], optional): any-of, normalised through the alias table.
- `engagement` (enum[], optional): default profile.engagements.
- `work_modes` (enum[] of REMOTE|HYBRID|ONSITE, optional): default profile.work_modes, else [REMOTE].
- `eligible_for` (ISO country, optional): default profile.home_country and profile.also_eligible_for, keeping postings open to any of them. A given country replaces them all. With several countries, `applied_filters` SHALL show them as a list.
- `include_unclear` (bool, optional): default true; includes postings whose remote scope is UNCLEAR or whose work mode is UNKNOWN.
- `min_rate_usd_day` (int, optional): default profile.min_rate_usd_day.
- `include_unrated` (bool, optional): default true.
- `status` (enum[], optional): default all statuses except DISMISSED.
- `first_seen_after` (string, optional): ISO-8601 instant, or a duration like "7d", "48h" or "P2W", interpreted relative to now.
- `max_posting_age_days` (int, 0 or more, optional): default profile.max_posting_age_days, else no limit; 0 means no limit. Leaves out NEW jobs posted before the start of the day (UTC) that many days ago; jobs with any other status are kept.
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

#### Scenario: Maximum posting age
- **WHEN** the profile has max_posting_age_days 14 and search_jobs is called with no arguments
- **THEN** a NEW job posted 14 days ago SHALL be returned, one posted 15 days ago SHALL NOT, and applied_filters SHALL show max_posting_age_days 14 with origin "profile"

#### Scenario: Maximum posting age switched off
- **WHEN** the profile has max_posting_age_days 14 and search_jobs is called with max_posting_age_days 0
- **THEN** jobs of any age SHALL be returned

#### Scenario: Invalid limit
- **WHEN** search_jobs is called with limit 500
- **THEN** the result SHALL be an isError result stating the allowed range 1–50

#### Scenario: Job with copies
- **WHEN** a job has two copies and matches the search
- **THEN** it SHALL appear once with listings 3
