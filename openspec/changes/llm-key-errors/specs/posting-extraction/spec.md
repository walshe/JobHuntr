## ADDED Requirements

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
