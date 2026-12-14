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
The store SHALL support querying postings by: free-text semantic query (vector similarity), skills (any-of), engagement set, work mode set, eligibility for a country, inclusion of UNCLEAR remote scope, minimum USD/day rate with optional inclusion of unrated postings, status set, and first_seen_at lower bound. It SHALL support sorting by relevance (only when a semantic query is given), newest first_seen_at, or highest usd_day_est, with cursor pagination.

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

