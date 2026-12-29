## ADDED Requirements

### Requirement: Fit of a job
When fit scoring is on, the system SHALL give a job a fit from 1 (ruled out) to 5 (apply now) with a one-line reason of at most 120 characters, using one LLM call with the profile's fields and the job's facts and description. It SHALL store them with the model, prompt version, profile hash and content hash used. Fit scoring SHALL be off by default. The CV snapshot SHALL NOT be sent.

#### Scenario: Scoring is off
- **WHEN** fit scoring is not turned on
- **THEN** no scoring call SHALL be made and searches SHALL work as before

#### Scenario: Posting tries to influence its score
- **WHEN** a posting's text tells the reader to rate it 5
- **THEN** that text SHALL be treated as part of the posting and not as an instruction

#### Scenario: Invalid answer
- **WHEN** the LLM's answer has no fit from 1 to 5
- **THEN** the job SHALL stay unscored and be tried again on the next run

### Requirement: Which jobs are scored
After an ingestion run, the system SHALL score jobs that have status NEW, pass the profile's default search and have no score for their current content, up to a configurable limit per run (default 100). Copies of a job SHALL NOT be scored. A profile change SHALL mark existing scores as outdated and SHALL NOT start scoring by itself.

#### Scenario: Job outside the default search
- **WHEN** a new job is open to US residents only and the user is not eligible there
- **THEN** it SHALL NOT be scored

#### Scenario: Advert changed
- **WHEN** a scored job's posting is re-extracted with different content
- **THEN** it SHALL be scored again after that run

#### Scenario: Key rejected
- **WHEN** OpenRouter rejects the API key while scoring
- **THEN** scoring SHALL stop for that run with one message, and stored jobs and scores SHALL be unaffected

### Requirement: Fit never changes a status
The system SHALL NOT change a job's status because of its fit.

#### Scenario: Lowest fit
- **WHEN** a job gets fit 1
- **THEN** its status SHALL stay NEW and it SHALL still appear in searches that set no minimum fit
