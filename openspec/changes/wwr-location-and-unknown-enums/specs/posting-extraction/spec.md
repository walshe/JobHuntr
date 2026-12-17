## MODIFIED Requirements

### Requirement: Remote scope classification
Remote scope SHALL be one of WORLDWIDE, REGION_RESTRICTED, TIMEZONE_RESTRICTED, UNCLEAR. Allowed regions SHALL be expressed as ISO 3166-1 alpha-2 country codes and/or the region tokens EU, EEA, EMEA, AMERICAS, NORTH_AMERICA, LATAM, APAC. A specific location the job board states for the posting (such as We Work Remotely's `country` field, or its "Headquarters:" line when it says the role is remote in a named country) SHALL restrict allowed regions to it, unless the posting text says explicitly that candidates may be in any country. A generic board default such as "Anywhere in the World" SHALL NOT override a restriction.

#### Scenario: Timezone-restricted posting
- **WHEN** a posting says "remote, must overlap 4 hours with US Eastern"
- **THEN** remote_scope SHALL be TIMEZONE_RESTRICTED and tz_overlap SHALL describe the constraint

#### Scenario: Remote with no stated restriction
- **WHEN** a posting says only "Remote"
- **THEN** remote_scope SHALL be UNCLEAR, not WORLDWIDE

#### Scenario: Board location in a Headquarters line
- **WHEN** a We Work Remotely item has region "Anywhere in the World", no country field, and text starting "Headquarters: Remote - United States"
- **THEN** remote_scope SHALL be REGION_RESTRICTED and allowed_regions SHALL contain US

#### Scenario: Board country field
- **WHEN** a We Work Remotely item has region "Anywhere in the World" and country "🇬🇧 United Kingdom of Great Britain and Northern Ireland"
- **THEN** remote_scope SHALL be REGION_RESTRICTED and allowed_regions SHALL contain GB

### Requirement: Validation and retry
Extraction output SHALL be validated against the posting schema. A value of an enumerated field that is not one of its allowed values SHALL be treated as not stated (UNKNOWN for engagement and work mode, null otherwise), with an extraction warning naming the field and value, and SHALL NOT by itself fail validation. On a parse or validation failure the system SHALL retry once, including the error in the request; if that also fails the raw document SHALL be marked extraction_failed with the error, and SHALL count as failed in the run.

#### Scenario: Retry succeeds
- **WHEN** the first model response is invalid JSON and the retry is valid
- **THEN** the posting SHALL be stored and no failure counted

#### Scenario: Value outside an enum
- **WHEN** the model answers `"ratePeriod": "UNKNOWN"` for a posting with no rate
- **THEN** the posting SHALL be stored with no rate period, its warnings SHALL mention ratePeriod, and no failure SHALL be counted
