## MODIFIED Requirements

### Requirement: Profile file
The system SHALL read a candidate profile from a YAML file at a configurable path (default `./profile.yaml`) with fields: home_country (ISO alpha-2), also_eligible_for (optional list of ISO alpha-2 codes: other countries whose postings the user can take), timezone (IANA), min_rate_usd_day (integer), max_posting_age_days (optional integer, 1 to 60: leave out unreviewed jobs posted longer ago than this many days), engagements (list of engagement values), work_modes (list of work mode values, default [REMOTE]), core_skills (list), avoid (list of free-text items), notes (free text). It SHALL also accept these optional fields for application packs: name (free text, used in CV file names), cv_snapshot (path to a Markdown file of facts about the candidate, typically a copy of their online CV), and cv_variants (list of {name, docx (path to the .docx), headline (the headline text as it appears in that .docx), description (one line saying which roles the variant suits)}). Application packs SHALL be on only when at least one variant has a name, a docx and a headline. In these paths a leading `~` SHALL mean the home folder and a relative path SHALL be relative to the profile file's folder. Problems with these optional fields (a missing file, a variant without a name, headline or description, duplicate variant names, a docx path that is not a .docx, an unknown key in a variant, a cv_variants value that is not a list of mappings, or a name or cv_snapshot that is not text, which is then ignored) SHALL be reported as warnings in the `profile://me` resource and SHALL NOT make the profile invalid, so search defaults keep applying; files SHALL be checked when the resource is read, not only when the file changes. The file SHALL be re-read when its content changes, without restarting the application.

#### Scenario: Edited profile takes effect
- **WHEN** the user changes min_rate_usd_day in the file from 500 to 600
- **THEN** the next search without an explicit min rate SHALL apply 600

#### Scenario: Invalid profile
- **WHEN** the profile file is missing or fails to parse
- **THEN** the system SHALL keep running, apply no profile defaults, and report the problem in the `profile://me` resource and in `applied_filters` of search results

#### Scenario: CV variants declared
- **WHEN** profile.yaml lists two cv_variants named "ai" and "agentic" with docx paths, headlines and descriptions
- **THEN** both SHALL be available for application packs and shown in the `profile://me` resource

#### Scenario: Misspelt variant key
- **WHEN** a cv_variant has `headlin: Engineer` instead of `headline` and the profile sets min_rate_usd_day 600
- **THEN** the profile SHALL load with min_rate_usd_day 600 applied to searches, and the `profile://me` resource SHALL warn about the unknown field 'headlin' and the missing headline

#### Scenario: No usable CV variant
- **WHEN** cv_variants lists only an empty entry, or a variant without a docx
- **THEN** application packs SHALL be off, and the `profile://me` resource SHALL say so and list the problems

#### Scenario: CV variant file missing
- **WHEN** a cv_variant's docx path does not exist
- **THEN** the profile SHALL still load, and the `profile://me` resource SHALL report the missing file

### Requirement: Profile supplies search defaults
When a search omits engagement, work modes, eligible country, minimum rate or maximum posting age, the system SHALL use the profile's engagements, work_modes, home_country together with also_eligible_for, min_rate_usd_day and max_posting_age_days respectively. Explicitly supplied arguments SHALL always override profile values.

#### Scenario: Explicit override
- **WHEN** the profile's engagements are [CONTRACT, FREELANCE] and a search specifies engagement [PERMANENT]
- **THEN** the search SHALL filter on PERMANENT only

#### Scenario: Other eligible countries
- **WHEN** the profile has home_country IE and also_eligible_for [GB], and a search omits eligible_for
- **THEN** the search SHALL keep postings open to IE or to GB, including postings restricted to GB only

#### Scenario: Not a country code
- **WHEN** also_eligible_for contains "UK"
- **THEN** the profile SHALL be reported as invalid, naming the value and the code GB

#### Scenario: Maximum posting age
- **WHEN** the profile has max_posting_age_days 14, and a search omits it
- **THEN** the search SHALL leave out NEW jobs posted more than 14 days ago

#### Scenario: Maximum posting age out of range
- **WHEN** max_posting_age_days is 0 or 61
- **THEN** the profile SHALL be reported as invalid, saying it must be 1 to 60, or removed for no limit
