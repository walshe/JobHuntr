## MODIFIED Requirements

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
