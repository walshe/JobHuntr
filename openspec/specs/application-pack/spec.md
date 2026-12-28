# application-pack Specification

## Purpose
When a job is shortlisted, prepare a folder for applying to it: the candidate's CV with only the role in its headline changed to suit the job (.docx and PDF), a short cover note drafted from facts the candidate provided and checked for invented skills, and a copy of the posting. The candidate's own CVs are only ever read. Archived change: `2026-12-28-application-pack`.
## Requirements
### Requirement: Pack on shortlisting
When `set_job_status` moves a job to SHORTLISTED from another status, the system SHALL queue an application pack build for that job after the status change is stored, and SHALL build queued packs in the background, one at a time. A queued build SHALL be skipped when a pack folder for the job already exists. Building a pack SHALL NOT delay, fail or roll back the status change. When no usable CV variant (one with a name, a docx and a headline) is configured, no pack SHALL be queued. Builds still queued or running when the application stops SHALL write nothing, and at start the system SHALL queue a build for each SHORTLISTED job without a pack folder that was shortlisted at most `jobhuntr.packs.requeue-days` days ago (default 7; 0 turns this off).

#### Scenario: Shortlisted job gets a pack
- **WHEN** a NEW job is set to SHORTLISTED and one CV variant is configured
- **THEN** a pack folder for the job SHALL exist shortly afterwards with the CV, the cover note and job.md

#### Scenario: Already shortlisted
- **WHEN** a job that is already SHORTLISTED is set to SHORTLISTED again
- **THEN** no build SHALL be queued

#### Scenario: Existing pack kept
- **WHEN** a job with an existing pack folder is dismissed and later shortlisted again
- **THEN** the existing folder and its files SHALL be left unchanged

#### Scenario: Build failure does not affect status
- **WHEN** the PDF converter is missing or the LLM call fails during a build
- **THEN** the job SHALL remain SHORTLISTED and the failure SHALL be logged and recorded in the pack's pack.json when a folder was created

#### Scenario: Restart while packs are queued
- **WHEN** the application stops while jobs shortlisted the day before are still queued, and starts again
- **THEN** those jobs SHALL be queued again, and a job shortlisted a month ago without a pack SHALL NOT be

#### Scenario: Packs off
- **WHEN** profile.yaml declares no CV variants and a job is shortlisted
- **THEN** no folder SHALL be created and no LLM call SHALL be made

### Requirement: Pack folder and files
Packs SHALL be written under a configurable root (`JOBHUNTR_APPLICATIONS_DIR`, default `$HOME/JobHuntr/applications`, with a leading `~` expanded), in a folder named `<company>-<title>-<job id>` in lowercase ASCII with separators collapsed and the name under 100 characters. An existing pack SHALL be found by its job id suffix. A pack SHALL contain: the CV as `<Name> CV - <Job title>.docx` and `.pdf` (`CV - <Job title>.*` when the profile has no name, with characters not allowed in file names removed); `cover-note.md`; `job.md` with the title, company, link, engagement, rate, remote scope, allowed regions and full description; and `pack.json` recording the job id, the CV variant chosen and its scores, the headline, the prompt version, the model, the build time, the generated file names and any warnings.

#### Scenario: Names from the job and profile
- **WHEN** a pack is built for job jp_7f3k2q "Senior AI Engineer (Contract)" at "Acme Ltd" with profile name "Alex Example"
- **THEN** the folder SHALL be `acme-ltd-senior-ai-engineer-contract-jp_7f3k2q` and it SHALL contain `Alex Example CV - Senior AI Engineer (Contract).docx` and `.pdf`

#### Scenario: Title changes after a pack exists
- **WHEN** a pack exists for jp_7f3k2q and the job's title is later re-extracted differently
- **THEN** a rebuild SHALL use the existing folder ending in `jp_7f3k2q` rather than creating a second one

#### Scenario: No name in profile
- **WHEN** profile.yaml has no name
- **THEN** the CV files SHALL be named `CV - <Job title>.docx` and `.pdf`

### Requirement: CV variants and choice
The system SHALL support one or more CV variants declared in the profile, each with a name, a `.docx` path, its current headline text and a one-line description. Unless a variant is requested, the system SHALL choose the variant whose embedding (of description and headline, using the local embedder) is most similar to the posting's embedding, and SHALL record the choice and all scores in pack.json. With one variant, it SHALL always be chosen.

#### Scenario: Agentic role picks the agentic CV
- **WHEN** variants "ai" (description "AI and ML engineering roles") and "agentic" (description "building LLM agents and agentic systems") exist and the posting is "Agentic Systems Engineer: build multi-agent workflows with MCP"
- **THEN** the "agentic" variant SHALL be chosen

#### Scenario: Requested variant
- **WHEN** a pack is built with cv_variant "ai"
- **THEN** the "ai" variant SHALL be used regardless of scores

### Requirement: Headline edit preserves the CV
The system SHALL copy the chosen variant's `.docx`, find every paragraph (in the body, tables, headers or footers) whose text equals the variant's configured headline ignoring surrounding whitespace, and replace each such paragraph's text with the new headline while keeping the formatting of its first run that holds text, keeping tabs as tabs and keeping runs that hold no text. The new headline SHALL be the drafted role followed by the variant's headline from its first `|` onwards, unchanged and with its spacing; when the variant's headline has no `|`, the new headline SHALL be the role alone. No other content of the document SHALL change. When the headline is not found, the build SHALL fail with a message naming the variant and the headline text it looked for.

#### Scenario: Headline replaced
- **WHEN** the variant's .docx has the paragraph "Software Engineer  |  Payments Systems, Go, Postgres" split across two runs, bold, and the drafted role is "Platform Engineer"
- **THEN** the copied .docx SHALL have one bold run reading "Platform Engineer  |  Payments Systems, Go, Postgres" in that paragraph and every other paragraph unchanged

#### Scenario: Headline repeated in a page header
- **WHEN** the configured headline appears in the body and again in a page header
- **THEN** both SHALL carry the new headline

#### Scenario: Headline without specialities
- **WHEN** the variant's headline is "Senior Software Engineer" with no `|` and the drafted role is "Senior Platform Engineer"
- **THEN** the new headline SHALL be "Senior Platform Engineer"

#### Scenario: Headline not found
- **WHEN** the configured headline text does not occur in the .docx
- **THEN** the build SHALL fail with a message naming the variant and quoting the headline it looked for, and the user's original .docx SHALL be unchanged

### Requirement: PDF rendering
The system SHALL render the edited `.docx` to PDF with LibreOffice headless, whose path is configurable (`JOBHUNTR_SOFFICE`, default found on the PATH or in the macOS LibreOffice app bundle), using a LibreOffice profile of its own so that a LibreOffice window the user has open is neither used nor changed, and SHALL run one conversion at a time. When no converter is available or conversion fails, the pack SHALL still be written with the `.docx`, and pack.json and the build result SHALL carry a warning saying how to install or configure the converter.

#### Scenario: No converter
- **WHEN** no converter is found
- **THEN** the pack SHALL contain the .docx, the cover note and job.md, but no .pdf, and a warning naming JOBHUNTR_SOFFICE

#### Scenario: LibreOffice already open
- **WHEN** the user has a LibreOffice document open while a pack is built
- **THEN** the conversion SHALL still produce the PDF and the user's open window and settings SHALL be unaffected

### Requirement: Headline keeps the layout
The drafted role SHALL be at most as long, in characters, as the variant's original role (the text before its first `|`, or the whole headline when it has none), so that the new headline is no longer than the original. When a PDF is rendered, the system SHALL also check that the new headline occupies a single line in the PDF and that the PDF has as many pages as the variant's unedited `.docx` rendered by the same converter. If either check fails, the system SHALL draft the role once more, naming the problem; if the retry also fails, the CV SHALL keep the variant's original headline and pack.json and the result SHALL say why. The comparison SHALL NOT use the user's own PDF, whose layout may come from another converter version.

#### Scenario: Role that wraps the headline
- **WHEN** the drafted role makes the headline wrap onto a second line in the rendered PDF, and the retry's role does too
- **THEN** the pack's CV SHALL keep the original headline and the result SHALL say the drafted role did not fit on one line

#### Scenario: Converter version changes the page count
- **WHEN** the variant's unedited .docx renders to three pages on this machine although the user's own PDF has two, and the edited CV also renders to three pages
- **THEN** the check SHALL pass, because the edited and unedited renders match

### Requirement: Profile snapshot
The system SHALL read the candidate facts used for drafting from the Markdown file named by the profile's `cv_snapshot` path, on each build. The system SHALL NOT fetch, create or modify this file. When `cv_snapshot` is not set or the file cannot be read, builds SHALL proceed using profile.yaml alone and SHALL report a warning.

#### Scenario: Snapshot missing
- **WHEN** cv_snapshot points to a file that does not exist
- **THEN** the pack SHALL still be built, drafted from profile.yaml alone, with a warning naming the path

#### Scenario: Edited snapshot is used
- **WHEN** the user adds a line to the snapshot file
- **THEN** the next build SHALL use the edited text

### Requirement: Headline and cover note drafting
The system SHALL draft the headline's role and the cover note with one LLM call using a versioned prompt, given the job's title, company, canonical skills and a description excerpt, the chosen variant's current headline, the profile snapshot and the profile notes. The role SHALL be one line of at most 60 characters without `|`; the note SHALL be at most 120 words. When `prepare_application` supplies a cover note, that text SHALL be written as the note instead of a drafted one, and pack.json SHALL record that the note was supplied. A later rebuild without a supplied note SHALL keep that note unchanged (with a warning saying so) while it is still in the folder; when the user deletes cover-note.md, the rebuild SHALL draft a new one.

#### Scenario: Drafted pack
- **WHEN** a pack is built without a supplied note
- **THEN** cover-note.md SHALL contain a note of at most 120 words and the CV headline SHALL start with the drafted role

#### Scenario: Supplied note
- **WHEN** prepare_application is called with cover_note "Hi, I build agentic systems in Java..."
- **THEN** cover-note.md SHALL contain exactly that text

#### Scenario: Supplied note survives a rebuild
- **WHEN** a pack's note was supplied and prepare_application is called again with another cv_variant and no cover_note
- **THEN** cover-note.md SHALL still contain the supplied note and the result SHALL include a warning that it was kept

### Requirement: Truthfulness check
Before writing, the system SHALL check that every canonical skill (in the skill normaliser's vocabulary) mentioned in the drafted role or note also appears in the profile snapshot or profile.yaml, and that the length limits hold. On a failed check it SHALL retry the LLM call once with the problems listed; if the retry also fails, the CV SHALL keep the variant's original headline, no cover note SHALL be written, and pack.json and the result SHALL say why. For a supplied note the check SHALL run and report problems as warnings without refusing the note.

#### Scenario: Invented skill caught
- **WHEN** the job lists Rust, the snapshot and profile never mention Rust, and the drafted note says "experienced in Rust"
- **THEN** the system SHALL retry, and if the retry still mentions Rust the pack SHALL have the original headline, no cover-note.md, and a warning naming Rust

#### Scenario: Supplied note with an unknown skill
- **WHEN** a supplied note mentions Rust and the user's material does not
- **THEN** the note SHALL be written and the result SHALL include a warning naming Rust

### Requirement: The user's CVs are only read
The system SHALL NOT modify, move, rename, delete or create files next to the CV `.docx` files named in profile.yaml. A build SHALL read the chosen CV once, into a private copy, and SHALL do every edit and conversion on copies; the PDF converter SHALL only open files in a temporary folder of its own. Files SHALL be written only as plain file names directly inside the pack folder, and never onto a file that is (or links to) a configured CV, whatever pack.json lists.

#### Scenario: Build and rebuild leave the CVs untouched
- **WHEN** a pack is built on shortlisting and rebuilt twice with prepare_application, with LibreOffice installed
- **THEN** each configured CV SHALL have the same bytes and modification time as before, and no new file SHALL appear in its folder

#### Scenario: Edited pack.json
- **WHEN** pack.json lists `../../cvs/backend.docx` or the absolute path of a configured CV, and prepare_application is called
- **THEN** that file SHALL be left alone and the result SHALL include a warning naming it

### Requirement: Personal files stay private
CV files, the profile snapshot and packs SHALL NOT be stored in the repository: the system SHALL only read CVs and the snapshot from the paths given in profile.yaml (itself gitignored), and the default pack root SHALL be outside the repository. Automated tests SHALL use a generated, fictional `.docx` and snapshot.

#### Scenario: Default pack root
- **WHEN** JOBHUNTR_APPLICATIONS_DIR is not set
- **THEN** packs SHALL be written under `$HOME/JobHuntr/applications`, outside the repository

