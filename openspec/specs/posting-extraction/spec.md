# posting-extraction Specification

## Purpose
TBD - created by archiving change remote-contract-search-mvp. Update Purpose after archive.
## Requirements
### Requirement: LLM extraction into normalised postings
The system SHALL extract each queued raw document into a job posting using a configurable chat model accessed through OpenRouter. HTML SHALL be reduced to clean text before extraction. Extraction SHALL produce: title, company, engagement, work mode, rate text, rate min/max, currency, rate period, remote scope, allowed regions, timezone overlap text, skills, a summary of at most 200 characters, cleaned description, posted time, and extraction warnings.

#### Scenario: Successful extraction
- **WHEN** a raw document describing "Senior Java contractor, 6 months, €600/day, remote within EU" is extracted
- **THEN** the posting SHALL have engagement CONTRACT, rate_min 600, currency EUR, rate_period DAY, remote_scope REGION_RESTRICTED and allowed_regions containing EU

#### Scenario: Non-job document
- **WHEN** a raw document is not a job or freelance posting
- **THEN** no posting SHALL be created and the raw document SHALL be marked as skipped

### Requirement: Engagement classification
Engagement SHALL be one of CONTRACT, FREELANCE, FIXED_TERM, PERMANENT, UNKNOWN.

#### Scenario: Ambiguous engagement
- **WHEN** a posting does not indicate whether the role is permanent or contract
- **THEN** engagement SHALL be UNKNOWN and an extraction warning SHALL be recorded

### Requirement: Work mode classification
Work mode SHALL be one of REMOTE (the job can be done fully remotely; occasional travel or in-person days at most about monthly, such as offsites, are allowed and SHALL be noted in the extraction warnings), HYBRID (regular office days required, or in person preferred with remote considered), ONSITE (in person only) or UNKNOWN (not stated). For HYBRID and ONSITE postings, allowed regions SHALL contain the office's country.

#### Scenario: Hybrid contract
- **WHEN** a posting says "Sheffield / Hybrid, 3 days per week onsite"
- **THEN** work_mode SHALL be HYBRID and allowed_regions SHALL contain GB

#### Scenario: Remote with occasional travel
- **WHEN** a posting says "Location: Shrivenham, UK (Remote with occasional travel)"
- **THEN** work_mode SHALL be REMOTE, remote_scope SHALL be REGION_RESTRICTED and allowed_regions SHALL contain GB

#### Scenario: Monthly in-person collaboration
- **WHEN** a posting says the role is remote with in-person collaboration 1–2 times a month
- **THEN** work_mode SHALL be REMOTE and the extraction warnings SHALL mention the in-person requirement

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

### Requirement: Rate normalisation
The system SHALL compute `usd_day_est` from the extracted rate using hourly × 8, monthly ÷ 21 and yearly ÷ 220, converted to USD with a configured static FX table, using rate_max when present, otherwise rate_min. `rate_confidence` SHALL be STATED when a numeric rate appears in the posting, INFERRED when derived from indirect text, and NONE when absent, in which case `usd_day_est` SHALL be null.

#### Scenario: Hourly rate
- **WHEN** a posting states "$90/hour"
- **THEN** usd_day_est SHALL be 720 and rate_confidence SHALL be STATED

#### Scenario: No rate
- **WHEN** a posting states "competitive rate"
- **THEN** usd_day_est SHALL be null and rate_confidence SHALL be NONE

### Requirement: Skill normalisation
Skills SHALL be lowercase canonical names, with common aliases mapped through a configurable alias table (e.g. "k8s" → "kubernetes", "golang" → "go").

#### Scenario: Alias mapped
- **WHEN** a posting lists "K8s" and "Golang"
- **THEN** skills SHALL contain "kubernetes" and "go"

### Requirement: Validation and retry
Extraction output SHALL be validated against the posting schema. A value of an enumerated field that is not one of its allowed values SHALL be treated as not stated (UNKNOWN for engagement and work mode, null otherwise), with an extraction warning naming the field and value, and SHALL NOT by itself fail validation. On a parse or validation failure the system SHALL retry once, including the error in the request; if that also fails the raw document SHALL be marked extraction_failed with the error, and SHALL count as failed in the run.

#### Scenario: Retry succeeds
- **WHEN** the first model response is invalid JSON and the retry is valid
- **THEN** the posting SHALL be stored and no failure counted

#### Scenario: Value outside an enum
- **WHEN** the model answers `"ratePeriod": "UNKNOWN"` for a posting with no rate
- **THEN** the posting SHALL be stored with no rate period, its warnings SHALL mention ratePeriod, and no failure SHALL be counted

### Requirement: Extraction versioning
Every posting SHALL record `extractor_version` combining the prompt version and model id. The system SHALL provide a way to re-extract all stored raw documents whose extractor version differs from the current one, without refetching.

#### Scenario: Re-extraction after prompt change
- **WHEN** the prompt version is bumped and re-extraction is triggered
- **THEN** each posting SHALL be re-extracted from its stored raw document, keeping its status, notes and first_seen_at

### Requirement: Embeddings
The system SHALL compute an embedding for each posting from title, company, summary and skills using a local embedding model, and SHALL recompute it whenever those fields change.

#### Scenario: Embedding stored
- **WHEN** a posting is created
- **THEN** it SHALL have a non-null embedding

### Requirement: RSS item extraction input
The extraction input for a raw document from an RSS source SHALL be built from its stored item XML as: the item's title and publication date; then the item's structured feed fields as `name: value` lines; then the item's full text reduced to clean text. The full text SHALL be the `<content:encoded>` content when the item has a non-empty one, and the `<description>` content otherwise. Structured feed fields SHALL be the item's child elements other than title, link, guid, pubDate, description, content:encoded and media or image elements, whose text is non-empty, at most 300 characters, and not a URL. Repeated elements with the same name SHALL be joined into one line, and field lines SHALL total at most 1,500 characters.

#### Scenario: Full text from content:encoded
- **WHEN** an RSS item has a 40-character `<description>` and a 3,500-character `<content:encoded>`
- **THEN** the extraction input SHALL contain the `<content:encoded>` text and not only the description

#### Scenario: Fallback to description
- **WHEN** an RSS item has no `<content:encoded>` element
- **THEN** the extraction input SHALL contain the `<description>` text

#### Scenario: Feed fields passed as hints
- **WHEN** an RSS item has `<type>Contract</type>` and `<region>Anywhere in the World</region>`
- **THEN** the extraction input SHALL contain the lines `type: Contract` and `region: Anywhere in the World` before the full text

#### Scenario: Repeated fields are joined
- **WHEN** an RSS item has several `<himalayasJobs:timezoneRestriction>` elements
- **THEN** the extraction input SHALL contain one line for that element with all its values

#### Scenario: Noise is left out
- **WHEN** an RSS item has `<media:content>`, `<guid>`, a `<himalayasJobs:companyLogo>` whose value is a URL, and an element with more than 300 characters of text
- **THEN** none of them SHALL appear as field lines in the extraction input

### Requirement: Failed LLM calls
When an extraction request to the LLM fails, the system SHALL classify the failure by its HTTP status. Rate limiting (429), server errors (5xx), timeouts and network errors SHALL be temporary: the document SHALL stay pending, with an error saying it will be retried, and SHALL be extracted again in a later run. A rejected key (401) or missing credits (402) SHALL be a settings error: the system SHALL make no further extraction requests in that run, the affected and remaining documents SHALL stay pending, and the run's error of each source with documents left SHALL include one message naming the problem, the setting to fix and the number of documents still pending. That message SHALL NOT make the source's fetch count as failed: a run whose sources fetched without error SHALL NOT be marked failed because of it. The stored error of a document that hit a settings error SHALL name the problem and SHALL NOT call it temporary. Other failures SHALL be treated as temporary.

#### Scenario: Expired key
- **WHEN** the API key has expired and a run has 40 pending documents
- **THEN** extraction SHALL stop after the first rejected requests, the run's errors SHALL include a message naming the expired key and `OPENROUTER_API_KEY`, and all 40 documents SHALL stay pending

#### Scenario: Fixed key
- **WHEN** the key is fixed and the application restarted
- **THEN** the next run SHALL extract the documents left pending, with no re-extraction step

#### Scenario: One document refused
- **WHEN** the LLM answers 403 or 404 for one document
- **THEN** the document SHALL stay pending with an error saying it will be retried, and the run SHALL carry on with the other documents

#### Scenario: Rate limited
- **WHEN** the LLM answers 429 for a document after the client's own retries
- **THEN** the document SHALL stay pending with an error saying it will be retried, and the run SHALL carry on with the other documents

