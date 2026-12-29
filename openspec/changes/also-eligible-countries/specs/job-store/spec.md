## MODIFIED Requirements

### Requirement: Filtered and semantic query
The store SHALL support querying jobs (postings that are not copies of another, see "Duplicate postings") by: free-text semantic query (vector similarity), skills (any-of), engagement set, work mode set, eligibility for one or more countries (open to any of them), inclusion of UNCLEAR remote scope, minimum USD/day rate with optional inclusion of unrated postings, status set, and first_seen_at lower bound. It SHALL support sorting by relevance (only when a semantic query is given), newest first_seen_at, or highest usd_day_est, with cursor pagination.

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

#### Scenario: Several eligible countries
- **WHEN** querying with eligible countries IE and GB
- **THEN** results SHALL include postings restricted to GB and postings restricted to the EU, and SHALL exclude postings restricted to US only
