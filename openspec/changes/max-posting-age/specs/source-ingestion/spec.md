## MODIFIED Requirements

### Requirement: Raw document storage with change detection
The system SHALL store every fetched raw document unchanged, unique by source and source reference. When a refetched document has the same content hash as the stored one, the system SHALL update only its last-seen time and, when the source now gives a newer posting date, the linked posting's `posted_at`, and SHALL NOT queue it for extraction. This SHALL also hold for a listing recognised as unchanged without being fetched. `posted_at` SHALL never move to an earlier date, including on re-extraction. When the hash differs, the system SHALL replace the body and queue it for re-extraction.

#### Scenario: Unchanged document
- **WHEN** a raw document is refetched with an identical content hash
- **THEN** no extraction SHALL be performed and the linked posting's `last_seen_at` SHALL be updated

#### Scenario: Changed document
- **WHEN** a raw document is refetched with a different content hash
- **THEN** the stored body SHALL be replaced and the document SHALL be re-extracted

#### Scenario: Renewed listing
- **WHEN** a listing first posted on 1 December is seen again with the same content hash and a posting date of 28 December
- **THEN** the posting's `posted_at` SHALL become 28 December and no extraction SHALL be performed
