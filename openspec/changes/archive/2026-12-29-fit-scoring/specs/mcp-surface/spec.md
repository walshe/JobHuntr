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
- `min_fit` (int 1–5, optional): only jobs scored at least this. Default none; jobs without a score are then left out.
- `sort` (enum relevance|newest|rate|fit, optional): default relevance when query is given, otherwise newest. `fit` puts the best first, then newest, with unscored jobs last.
- `limit` (int 1–50, optional): default 20.
- `cursor` (string, optional).

It SHALL return a JSON object with:
- `applied_filters`: every filter actually applied, including defaults and their origin (argument or profile);
- `results`: rows of {id, title, company, engagement, rate {text, usd_day_est, confidence}, remote {mode, scope, regions, tz}, skills (at most 6), summary, first_seen (date), status, fit {score, reason, outdated} (absent when not scored), listings (the number of postings of this job: 1 plus its copies whose source still describes a job)};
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

#### Scenario: Best fit first
- **WHEN** search_jobs is called with sort fit
- **THEN** jobs SHALL be ordered by fit from 5 to 1, newest first within a level, and unscored jobs last

### Requirement: Tool groups and annotations
Each tool SHALL belong to exactly one group: read (search_jobs, get_job, get_run), write (set_job_status, prepare_application) or trigger (refresh_sources, score_jobs). Read tools SHALL carry readOnlyHint=true. set_job_status SHALL carry readOnlyHint=false, idempotentHint=true, destructiveHint=false. refresh_sources and score_jobs SHALL carry readOnlyHint=false, destructiveHint=false. prepare_application SHALL carry readOnlyHint=false, destructiveHint=true, idempotentHint=false, openWorldHint=true. Each group SHALL map to one OAuth scope: read to `jobs:read`, write to `jobs:write`, trigger to `jobs:trigger`; resources and prompts SHALL count as read. The scope SHALL be enforced only when authentication is on.

#### Scenario: Annotations advertised
- **WHEN** a client lists tools
- **THEN** search_jobs SHALL report readOnlyHint true and set_job_status SHALL report idempotentHint true

#### Scenario: prepare_application needs write
- **WHEN** authentication is on and prepare_application is called with a token holding only jobs:read
- **THEN** the call SHALL be refused with a message naming the jobs:write scope

#### Scenario: Group decides the scope
- **WHEN** authentication is on and a tool is called
- **THEN** the scope required SHALL be the one mapped from that tool's group, with no per-tool override

## ADDED Requirements

### Requirement: score_jobs tool
The tool SHALL be in the trigger group, because it makes paid LLM calls. It SHALL accept `rescore` (bool, optional, default false: also score jobs whose score is outdated) and `limit` (int 1–500, optional, default 100). It SHALL score jobs by the rules of the fit-scoring capability and return {scored, failed, remaining, error (null when none)}. When fit scoring is off it SHALL return an error that says how to turn it on.

#### Scenario: Backlog
- **WHEN** 300 jobs have no score and score_jobs is called with limit 100
- **THEN** 100 jobs SHALL be scored and `remaining` SHALL be 200

#### Scenario: After a profile change
- **WHEN** the profile changed and score_jobs is called with rescore true
- **THEN** jobs with outdated scores SHALL be scored again against the current profile
