# source-ingestion Specification

## Purpose
TBD - created by archiving change remote-contract-search-mvp. Update Purpose after archive.
## Requirements
### Requirement: Source connector abstraction
The system SHALL define a source connector contract that discovers listing references since a given instant and fetches each reference as a raw document containing source id, source reference, URL, fetch time, content type, body and content hash. Each connector SHALL be individually enabled or disabled via configuration.

#### Scenario: Disabled connector is skipped
- **WHEN** an ingestion run starts and a connector is disabled in configuration
- **THEN** the run SHALL NOT invoke that connector and SHALL NOT report it in the run's per-source results

### Requirement: Remotive connector
The system SHALL provide a connector that fetches remote job listings from the Remotive public API for a configurable set of categories (default: software-development, devops, data, artificial-intelligence), producing one raw document per listing keyed by the Remotive job id.

#### Scenario: Listings fetched for configured categories
- **WHEN** the Remotive connector runs with categories software-development and data
- **THEN** it SHALL produce a raw document for each listing returned for those categories, with `source_ref` equal to the Remotive job id

### Requirement: Hacker News hiring threads connector
The system SHALL provide a connector that locates the current and previous month's "Ask HN: Who is hiring?" threads via the HN Algolia API by title (not by author), and produces one raw document per top-level comment keyed by the HN comment id. The "Freelancer? Seeking freelancer?" threads SHALL NOT be ingested: in spike 2, six months of them contained no hiring posts. Non-job comments in the hiring threads are left to extraction, which marks them skipped.

#### Scenario: Top-level comments become raw documents
- **WHEN** the HN connector runs and the current month's "Who is hiring?" thread has 400 top-level comments
- **THEN** it SHALL produce 400 raw documents, each with `source_ref` equal to the comment id and `url` linking to the comment

#### Scenario: Thread located by title
- **WHEN** the current month's thread titled "Ask HN: Who is hiring? (<Month> <Year>)" exists
- **THEN** the connector SHALL find it by its title, whichever account posted it

#### Scenario: Freelancer threads ignored
- **WHEN** an "Ask HN: Freelancer? Seeking freelancer?" thread exists for the month
- **THEN** the connector SHALL NOT produce raw documents from it

### Requirement: RSS feed connector
The system SHALL provide a generic RSS connector configured with zero or more RSS sources. Each RSS source SHALL have a source id (normally the site, e.g. `jobserve`) and one or more feed URLs. Feed URLs SHALL be configurable through environment variables so that personal or tokenised feed URLs are not committed. On each run the connector SHALL fetch every feed of the source and produce one raw document per `<item>`, whose body is that item's XML. Its `source_ref` SHALL be the item's `<guid>`, or its `<link>` when there is no guid. Its content hash SHALL be computed over the item's title, link and description only, plus its `<content:encoded>` text when the item has one. Every RSS source SHALL appear as a separate source in run results, `refresh_sources` and `sources://status`. Adding an RSS source SHALL need configuration only, with no code change.

#### Scenario: Same job in several feeds of one source
- **WHEN** an RSS source has two feed URLs and both return an item with the same guid
- **THEN** the run SHALL store a single raw document for that guid and extract it at most once

#### Scenario: Item without a guid
- **WHEN** a feed item has no `<guid>` element
- **THEN** its `source_ref` SHALL be the item's `<link>`

#### Scenario: Feed re-serves an unchanged item
- **WHEN** a feed returns an item already stored and its title, link and description are unchanged, even if the channel's `pubDate` or `lastBuildDate` changed
- **THEN** the item SHALL be treated as unchanged and SHALL NOT be re-extracted

#### Scenario: Full text changes in content:encoded
- **WHEN** a feed returns an already-stored item whose `<content:encoded>` text changed while its title, link and description did not
- **THEN** the item SHALL be treated as changed and SHALL be re-extracted

#### Scenario: Item without content:encoded keeps its hash
- **WHEN** an item has no `<content:encoded>` element
- **THEN** its content hash SHALL be the same as before this change, so stored items from such feeds are not re-extracted because of it

#### Scenario: Empty feed
- **WHEN** a feed returns a valid channel with no items
- **THEN** the source SHALL complete without error and with zero fetched documents

#### Scenario: One feed of a source fails
- **WHEN** one feed URL of an RSS source returns an HTTP error or invalid XML and the source's other feeds succeed
- **THEN** documents from the successful feeds SHALL be stored and the source's entry in the run results SHALL carry an error message naming the failing feed

### Requirement: Raw document storage with change detection
The system SHALL store every fetched raw document unchanged, unique by source and source reference. When a refetched document has the same content hash as the stored one, the system SHALL update only its last-seen time and SHALL NOT queue it for extraction. When the hash differs, the system SHALL replace the body and queue it for re-extraction.

#### Scenario: Unchanged document
- **WHEN** a raw document is refetched with an identical content hash
- **THEN** no extraction SHALL be performed and the linked posting's `last_seen_at` SHALL be updated

#### Scenario: Changed document
- **WHEN** a raw document is refetched with a different content hash
- **THEN** the stored body SHALL be replaced and the document SHALL be re-extracted

### Requirement: Ingestion runs
The system SHALL execute ingestion as runs, each with an id of the form `run_<n>`, a trigger (SCHEDULED or MANUAL), a status (RUNNING, DONE, FAILED) and per-source counts: fetched, unchanged, extracted, new_jobs, failed, and an error message if the source failed. At most one run SHALL execute at a time. A failure in one source SHALL NOT abort other sources in the same run.

#### Scenario: Scheduled run
- **WHEN** the configured schedule fires (default every 6 hours) and no run is in progress
- **THEN** a run with trigger SCHEDULED SHALL start across all enabled sources

#### Scenario: Run requested while another is in progress
- **WHEN** a run is requested while a run is RUNNING
- **THEN** the system SHALL NOT start a new run and SHALL return the id of the in-progress run

#### Scenario: One source fails
- **WHEN** the HN connector throws during a run and the Remotive connector succeeds
- **THEN** the run SHALL complete with status DONE, Remotive counts recorded, and the HN entry carrying the error message

