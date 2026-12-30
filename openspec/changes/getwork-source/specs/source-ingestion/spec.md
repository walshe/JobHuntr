## ADDED Requirements

### Requirement: getwork.dev connector
The system SHALL provide a connector with source id `getwork` that reads jobs from the getwork.dev JSON API. It SHALL search remote jobs in each configured country separately (ISO alpha-2, default IE, GB, FR, BE, NL, PL, IL, AE, HK) and in each configured region (default europe and global), limited to configured roles (default backend, software, fullstack, ml). For each configured company (default elastic) it SHALL also search the same places and roles whatever the work mode. It SHALL page through all results, searching per role when a search has more results than the API can page through, and SHALL report a search it could not read completely. It SHALL produce one raw document per job, keyed by the getwork job id, whose body is the job's detail JSON including the full description and whose URL is the job's getwork.dev page. It SHALL pause before each request (configurable, default 1 second).

#### Scenario: Several pages
- **WHEN** the API reports 250 jobs and returns 100 per page
- **THEN** the connector SHALL discover all 250

#### Scenario: Company the site labels wrongly
- **WHEN** Elastic is a listed company and has a backend job for Ireland marked on-site
- **THEN** the job SHALL be stored, and its work mode SHALL come from extraction

#### Scenario: On-site job of another company
- **WHEN** a company that is not listed has a job in Poland marked on-site
- **THEN** the connector SHALL NOT store it

#### Scenario: Role posted separately for two countries
- **WHEN** a company has one posting of a role for the UK and another for Ireland, and the Europe search lists only the UK one
- **THEN** the Irish posting SHALL still be found, by the search for Ireland

#### Scenario: Job in both queries
- **WHEN** a job is returned for Europe and also as a worldwide job
- **THEN** one raw document SHALL be stored for it

#### Scenario: Rate limited
- **WHEN** the API answers a request with HTTP 429
- **THEN** the connector SHALL make no more requests in that run, and the jobs not read SHALL be requested on the next run

#### Scenario: One detail request fails
- **WHEN** the detail request of one job fails
- **THEN** the other jobs SHALL be stored, the source's entry in the run results SHALL carry an error, and the job SHALL be requested again on the next run

### Requirement: Unchanged listings are not fetched again
When a connector discovers a listing without its content but with the input of its content hash, and that hash equals the one stored for the listing, the system SHALL NOT fetch the listing. It SHALL count it as unchanged and update the last-seen times of the document and its posting.

#### Scenario: Known listing
- **WHEN** a run discovers a stored getwork job whose list entry has not changed
- **THEN** no detail request SHALL be made for it and its posting's `last_seen_at` SHALL be updated

#### Scenario: Changed listing
- **WHEN** the list entry of a stored job has changed, for example its salary
- **THEN** the job SHALL be fetched, stored and re-extracted
