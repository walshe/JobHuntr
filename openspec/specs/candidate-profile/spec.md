# candidate-profile Specification

## Purpose
TBD - created by archiving change remote-contract-search-mvp. Update Purpose after archive.
## Requirements
### Requirement: Profile file
The system SHALL read a candidate profile from a YAML file at a configurable path (default `./profile.yaml`) with fields: home_country (ISO alpha-2), timezone (IANA), min_rate_usd_day (integer), engagements (list of engagement values), work_modes (list of work mode values, default [REMOTE]), core_skills (list), avoid (list of free-text items), notes (free text). The file SHALL be re-read when its content changes, without restarting the application.

#### Scenario: Edited profile takes effect
- **WHEN** the user changes min_rate_usd_day in the file from 500 to 600
- **THEN** the next search without an explicit min rate SHALL apply 600

#### Scenario: Invalid profile
- **WHEN** the profile file is missing or fails to parse
- **THEN** the system SHALL keep running, apply no profile defaults, and report the problem in the `profile://me` resource and in `applied_filters` of search results

### Requirement: Profile supplies search defaults
When a search omits engagement, work modes, eligible country or minimum rate, the system SHALL use the profile's engagements, work_modes, home_country and min_rate_usd_day respectively. Explicitly supplied arguments SHALL always override profile values.

#### Scenario: Explicit override
- **WHEN** the profile's engagements are [CONTRACT, FREELANCE] and a search specifies engagement [PERMANENT]
- **THEN** the search SHALL filter on PERMANENT only

