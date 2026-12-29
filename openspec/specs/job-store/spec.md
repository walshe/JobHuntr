# job-store Specification

## Purpose
TBD - created by archiving change remote-contract-search-mvp. Update Purpose after archive.
## Requirements
### Requirement: Posting identity and timestamps
Each posting SHALL have an id of the form `jp_` followed by six lowercase alphanumeric characters, stable for the life of the posting. Each posting SHALL record `first_seen_at` (when the system first stored it), `last_seen_at` (when its source last returned it) and `posted_at` (as stated by the source, nullable).

#### Scenario: Re-seen posting
- **WHEN** an existing posting is returned again by its source
- **THEN** its id and first_seen_at SHALL be unchanged and last_seen_at SHALL be updated

### Requirement: Status lifecycle
Each posting SHALL have a status among NEW, SHORTLISTED, APPLIED, IN_PROCESS, OFFER, REJECTED, DISMISSED. New postings SHALL start as NEW. Any status SHALL be settable from any other status. Each change SHALL be recorded as a status event with the new status, an optional note and a timestamp. Setting a posting to its current status SHALL NOT create an event.

#### Scenario: Status change recorded
- **WHEN** a NEW posting is set to SHORTLISTED with note "good fit"
- **THEN** its status SHALL be SHORTLISTED and a status event with that note SHALL exist

#### Scenario: Same status is a no-op
- **WHEN** a SHORTLISTED posting is set to SHORTLISTED
- **THEN** no status event SHALL be created

#### Scenario: Re-extraction preserves status
- **WHEN** a posting with status APPLIED is re-extracted
- **THEN** its status and status history SHALL be unchanged

### Requirement: Filtered and semantic query
The store SHALL support querying jobs (postings that are not copies of another, see "Duplicate postings") by: free-text semantic query (vector similarity), skills (any-of), engagement set, work mode set, eligibility for a country, inclusion of UNCLEAR remote scope, minimum USD/day rate with optional inclusion of unrated postings, status set, and first_seen_at lower bound. It SHALL support sorting by relevance (only when a semantic query is given), newest first_seen_at, or highest usd_day_est, with cursor pagination.

#### Scenario: Work mode filter
- **WHEN** querying with work modes [REMOTE]
- **THEN** results SHALL exclude HYBRID and ONSITE postings, and SHALL include UNKNOWN postings only when UNCLEAR inclusion is requested

#### Scenario: Eligibility filter
- **WHEN** querying with eligible country IE
- **THEN** results SHALL include WORLDWIDE postings, REGION_RESTRICTED postings whose allowed regions contain IE or a region that includes IE (e.g. EU, EMEA), and TIMEZONE_RESTRICTED postings; and SHALL exclude postings restricted to US only

#### Scenario: Unrated inclusion
- **WHEN** querying with min_rate_usd_day 500 and include_unrated true
- **THEN** results SHALL include postings with usd_day_est ≥ 500 and postings with rate_confidence NONE, and SHALL exclude postings with usd_day_est < 500

#### Scenario: Pagination stability
- **WHEN** a query returns a next cursor and the same query is repeated with that cursor
- **THEN** the next page SHALL contain no postings from the first page

#### Scenario: Copies are not returned
- **WHEN** a job has two copies and a query matches all three postings
- **THEN** the results SHALL contain the job once and neither copy

### Requirement: Duplicate postings
When a posting is stored, the system SHALL compute its match key and, if a job (a posting that is not a copy) with the same key exists, SHALL link the posting to it as a copy; otherwise the posting SHALL be a job. The match key SHALL be built from the normalised company, the normalised title and the engagement type; for a posting without a company it SHALL also include the normalised description, so that postings without a company match only when their descriptions are the same. Normalising SHALL ignore case, punctuation, a leading source category tag (such as "(IT)") and gender markers (such as "(m/w/d)", but not other slash abbreviations such as "(H/W)"), and SHALL keep symbols that tell technologies apart (C#, C++ and C SHALL differ). A placeholder company (such as "unknown", "Undisclosed Client" or "Confidential") SHALL count as no company, and a posting with neither a company nor a description SHALL NOT match any other. Among postings sharing a key, the job SHALL be one already triaged (status other than NEW, the most recent change winning), otherwise the earliest first seen; linking SHALL NOT make a triaged posting a copy of a NEW one. Copies SHALL keep their own source link, description and extraction, and SHALL NOT themselves have copies. Copies SHALL carry their job's status. A posting whose source no longer describes a job SHALL NOT be the job while its group has a posting that does; the posting that takes over SHALL keep the job's status, status history and application pack. The status history SHALL include the changes made on each of the job's postings. When a posting's key changes, a copy that leaves its group, and the copies a job leaves behind, SHALL return to the last status set on them (NEW if none). Search filters SHALL apply to the job's own fields. The status SHALL be the job's: any operation given a copy's id (get_job, set_job_status, prepare_application) SHALL act on its job and report the id as given. Existing postings SHALL be linked once by the same rule.

#### Scenario: Same job listed in two cities
- **WHEN** a source stores "(IT) AI Architect (m/w/d)" at "Example GmbH", CONTRACT, twice with different links
- **THEN** the second posting SHALL be a copy of the first, and search SHALL return one job with 2 listings

#### Scenario: No company, different descriptions
- **WHEN** two postings without a company have the same title and engagement but different descriptions
- **THEN** both SHALL be jobs

#### Scenario: Repost of a dismissed job
- **WHEN** a job is DISMISSED and a new posting matching it is stored
- **THEN** the new posting SHALL be a copy, and search with the default statuses SHALL NOT return it

#### Scenario: Re-extraction joins a triaged job to a NEW one
- **WHEN** a SHORTLISTED job is re-extracted and its key now matches an earlier NEW job
- **THEN** the SHORTLISTED posting SHALL stay the job and the NEW one SHALL become its copy

#### Scenario: A shortlisted job's listing closes
- **WHEN** a SHORTLISTED job with a live copy is re-extracted and its source no longer describes a job
- **THEN** the copy SHALL become the job, SHORTLISTED, with the same history and pack, and the closed posting's id SHALL still resolve to it

#### Scenario: A copy of a dismissed job turns out to be another job
- **WHEN** a copy of a DISMISSED job is re-extracted and its key now matches a NEW job
- **THEN** that job SHALL stay NEW and visible

#### Scenario: Status through a copy
- **WHEN** set_job_status is called with a copy's id and SHORTLISTED
- **THEN** the job's status SHALL be SHORTLISTED and the result SHALL list the copy's id as updated

