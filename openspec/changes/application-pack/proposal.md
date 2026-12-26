## Why

Shortlisting a job in JobHuntr is where the tool stops: applying still means opening the CV, editing
the headline by hand, saving a copy under a sensible name, and writing a short note. That is the same
ten minutes for every shortlisted job, and the job posting itself can vanish before the interview.
JobHuntr already knows the job and the candidate, so it can prepare the application material the
moment a job is shortlisted.

## What Changes

- When a job is set to SHORTLISTED, JobHuntr prepares an **application pack**: a folder for that job,
  outside the repo (default `~/JobHuntr/applications/<company>-<title>-<job id>/`), containing:
  - **The CV**, a copy of one of the user's CV variants with only its headline changed to suit the
    job, as `.docx` (edited from the user's `.docx` source) and as `.pdf` (rendered from that copy).
    The files are named after the job title, e.g. `<Name> CV - Senior AI Engineer.pdf`.
  - **A cover note**, at most about 120 words, drafted by the server's LLM.
  - **`job.md`**, a snapshot of the posting as it was (title, company, link, rate, remote scope,
    description), because postings disappear.
- **CV variants.** The user has more than one CV (today: a backend engineer CV and an enterprise
  backend consultant and AI engineer CV). Each variant is declared in `profile.yaml` with its `.docx` path, its current headline
  and a one-line description. JobHuntr picks the variant that best fits the job; the user can
  override the choice.
- **Profile snapshot.** A Markdown copy of the user's online CV, prepared once outside JobHuntr and
  kept with the user's CVs. `profile.yaml` points to it. JobHuntr only reads it and never fetches the
  website. The headline and the cover note may state only facts found in this snapshot or in
  `profile.yaml`.
- **New MCP tool `prepare_application`** (write group): builds or rebuilds the pack for one job, and
  lets the client choose the CV variant or supply its own cover note (so Claude can rewrite the note
  with the user and save it).
- **`set_job_status`** reports which shortlisted jobs had a pack queued. Pack building runs in the
  background and never delays or fails the status change.

## Non-goals / Deferred

- **A pack for every job found.** Packs are made on shortlisting or on request only; most found jobs
  are never applied to.
- **Rewriting the CV body.** Only the headline changes. Reordering or rewording experience per job is
  deferred.
- **Sending applications** or filling in application forms. JobHuntr prepares; the user applies.
- **Editing PDF CVs.** The `.docx` is the source; the PDF is always rendered from it.
- **Languages other than English**, and other document formats (LaTeX, Google Docs).
- **Cover letters in a formal letter layout.** The note is short plain text, meant to be pasted into a
  form or an email.
- **Fetching or refreshing the snapshot from JobHuntr.** The snapshot is prepared outside the app;
  the user refreshes it by hand (or asks Claude to) when the website changes.
- **Tracking which packs were sent.** The status lifecycle (APPLIED, …) already covers that.

## Capabilities

### New Capabilities
- `application-pack`: the folder per shortlisted job, CV variant choice, headline edit and PDF
  rendering, file naming, the cover note, the job snapshot, the profile snapshot, and the
  truthfulness rule.

### Modified Capabilities
- `candidate-profile`: the profile file gains optional fields for the candidate's name, the path to
  the profile snapshot and the CV variants.
- `mcp-surface`: a new `prepare_application` tool in the write group (so six tools), and
  `set_job_status` reports queued packs.

## Impact

- **Code:** a new package `dev.jobhuntr.application` (pack builder, docx editing, PDF rendering,
  variant choice, drafting); `profile` (new fields); `mcp` (new tool, `set_job_status` hook); the job status
  service publishes an event when a job becomes SHORTLISTED.
- **Dependencies:** Apache POI for `.docx` editing; Apache PDFBox to check the rendered PDF's layout.
  PDFs are rendered by LibreOffice headless, an external program (chosen by the spike over docx4j).
- **LLM cost:** one call per pack for the headline and the note (well under a cent with the default
  model). No calls when no CV variants are configured.
- **Files and privacy:** CVs, the profile snapshot and the packs are personal and stay outside the
  repo or gitignored. Tests use a generated, fictional `.docx`.
- **OAuth:** the new tool is in the write group, so it needs `jobs:write` when OAuth is on
  (`JOBHUNTR_MCP_AUTH`, archived change `mcp-oauth`).
