## Context

JobHuntr finds and stores jobs. The user reviews them in Claude Code or Claude Desktop and marks the
interesting ones SHORTLISTED with `set_job_status`, often in bulk through the `triage_new` prompt.
Applying is then manual. This change prepares the material for each shortlisted job (see
`proposal.md`).

Facts that shape the design:
- The user keeps their CVs as `.docx` and `.pdf`, in two variants: a backend engineer CV and an
  enterprise backend consultant and AI engineer CV, in a personal folder outside the repo. In both,
  the headline is the second paragraph of the body, a plain paragraph of one or two runs in the form
  "<role> | <specialities>", with no text boxes, tables or headers (checked 2026-12-25, task 1.1).
- Their online CV is a website. A Markdown snapshot of it was prepared once, outside JobHuntr, and
  saved next to the CVs (2026-12-25).
- Everything personal is outside the public repo or gitignored: `profile.yaml`, `.env`. CVs, the
  profile snapshot and the packs join that list.
- Postings are already normalised: title, company, canonical skills (`SkillNormaliser`), rate,
  remote scope, and a local embedding per posting (`LocalEmbedder`, all-MiniLM-L6-v2).
- The server already calls an LLM through OpenRouter for extraction (Spring AI, cheap default model).
- LibreOffice is installed on the user's Mac (`soffice` inside
  `/Applications/LibreOffice.app`, not on the PATH).
- Tool groups map onto OAuth scopes (read, write, trigger) when the optional OAuth mode is on
  (archived change `mcp-oauth`).

## Goals / Non-Goals

**Goals:**
- Shortlisting a job produces a ready-to-use folder without any further step.
- The CV keeps the user's layout exactly; only the role at the start of the headline changes.
- Nothing in a pack states something about the user that is not in their own profile material.
- The user can redo a pack, pick another CV variant, or replace the note from Claude.
- A failure to build a pack never affects the status change or the rest of JobHuntr.

**Non-Goals:** see the proposal's Non-goals. In short: no packs for unshortlisted jobs, no CV body
rewriting, no sending, no PDF editing, English only.

## Decisions

### D1. Build packs on the SHORTLISTED transition, in the background
A pack is queued for each job that `set_job_status` actually moves to SHORTLISTED (the `updated` ids,
not `unchanged` ones), after the status transaction commits. A single background worker builds packs
one at a time. `set_job_status` returns at once with `packs_queued` listing those ids. An automatic
build never touches a pack folder that already exists, so re-shortlisting a job keeps what the user
has edited.

- *Alternative: a tool only, no automatic trigger.* Simpler, but the user asked for packs to appear
  on shortlisting, and forgetting to call the tool is the common case.
- *Alternative: build for every job found.* Rejected in the proposal: clutter and wasted LLM calls.
- *Alternative: build inside the `set_job_status` call.* A batch of 15 shortlists would take a minute
  and a converter failure would surface as a status-change error.

### D2. The server drafts the note; the client can replace it
One LLM call per pack drafts the headline and the note. `prepare_application` accepts an optional
`cover_note`: when given, it is written as is (no LLM call for the note) so Claude can rewrite the
note with the user and save it. The truthfulness check (D6) still runs on a supplied note, and
reports problems as warnings rather than refusing, because the user is in the loop.

- *Alternative: the client writes every note (an MCP prompt).* Free and interactive, but nothing
  happens on a bulk shortlist, which defeats D1.
- *Alternative: server only.* Loses the "make it less formal" loop with Claude.

### D3. Edit the `.docx` with Apache POI, finding the headline by its text
Each CV variant in `profile.yaml` declares its `.docx` path and its current `headline` text. The
builder copies the `.docx`, finds every paragraph whose text equals the configured headline
(ignoring surrounding whitespace; searching body paragraphs, tables, headers and footers, since a CV
may repeat its headline in a page header), puts the text in the first run that holds text and removes
the paragraph's other text runs, so that run's formatting is kept. Tabs stay tab elements, and runs
without text (an icon, a field) are kept. Leading whitespace is kept. A headline partly inside a content
control or field is refused with a message rather than edited. Group 3's review added these cases;
the user's CVs need none of them. If
the headline is not found, the build fails with a message naming the variant and the text it looked
for.

Confirmed by the spike (task 1.2, 2026-12-26) on both real CVs: the headline is one bold run (one CV
also has an empty second run), the edit changes only that paragraph, and the copy renders identically
apart from the headline. POI re-serialises the other parts when it saves (attribute order, whole-second
timestamps, four empty relationship parts added); their content is unchanged.

- *Alternative: a placeholder such as `{{HEADLINE}}` in the user's `.docx`.* Robust, but the user's
  real CV would then show the placeholder. Not needed: text matching worked on both CVs.
- *Alternative: Word content controls or bookmarks.* Needs the user to edit their CV in Word first.
- *Alternative: editing the PDF.* Not reliable; out of scope.

### D4. Render the PDF with LibreOffice headless (decided by the spike)
The edited `.docx` is converted with `soffice --headless --convert-to pdf`. The path to `soffice` is
configurable (`JOBHUNTR_SOFFICE`), defaulting to the PATH and then the macOS app bundle. If no
converter is found or conversion fails, the pack is still written with the `.docx` only, and the
build result carries a warning saying how to install or configure LibreOffice.

The converter runs with its own LibreOffice profile (`-env:UserInstallation=` a folder under the
applications root), so it neither clashes with a LibreOffice window the user has open nor touches
their settings, and conversions run one at a time (the pack worker is single-threaded already). After a timeout or an
interrupt the converter is killed with its child processes (on Linux the work is done by a child
`soffice.bin`), since a survivor would hold the profile and block every later conversion.

Spike findings (tasks 1.3–1.4, 2026-12-26): the user's own PDFs were exported from LibreOffice, so
LibreOffice is their tool already. It keeps fonts, colours, tab-aligned dates and all links, takes
about two seconds per file, and the edited copy differs from the unedited one only in the headline.
But the page layout depends on the LibreOffice version: one CV, unedited, comes out a page longer on
LibreOffice 25.2 than in the user's PDF from 24.2 (lines spaced slightly wider). So the pack compares
its PDF with the **unedited `.docx` rendered by the same converter**, never with the user's own PDF
(D6b).

- *Alternative: a Java library.* docx4j with FOP was tried on the edited CVs: it swapped the fonts to
  Times and Helvetica, dropped the colours, broke the tab-aligned role and date lines, and took 7–19
  seconds per file. Rejected.
- *Alternative: Microsoft Word through AppleScript.* Best fidelity, macOS only and needs Word.

### D5. Pick the CV variant with local embeddings
The builder embeds each variant's `description` plus `headline` with the existing local embedder and
picks the variant whose embedding is most similar to the posting's stored embedding. The choice, and
the scores, are recorded in the pack. `prepare_application` takes an optional `cv_variant` to
override it. With one variant configured, it is always used. If the embedder fails or the posting has
no embedding, a requested variant is still used, and otherwise the first variant, with a warning.

- *Alternative: ask the LLM to choose.* Costs a call, less predictable, and harder to test.
- *Alternative: rules on job skills (e.g. "agent" in the title).* Brittle and needs maintaining.

### D6. One structured LLM call, checked for invented facts
Inputs: job title, company, canonical skills and a description excerpt; the chosen variant's current
headline; the profile snapshot; and `profile.yaml` notes. The model returns JSON `{role,
cover_note}`.

**Only the role changes (D6a).** The user's headlines have the form "<role> | <specialities>". The
model drafts only the role; the builder keeps everything from the first `|` onwards exactly as in the
variant's headline, spacing included. For example (fictional), "Software Engineer  |  Payments Systems, Go,
Postgres" becomes "Platform Engineer  |  Payments Systems, Go, Postgres" for a platform role. A headline without `|` is
replaced by the role alone. Chosen by the user as the safest option for now (2026-12-25): the line
keeps its length and layout, and the specialities stay as the user wrote them.

**The headline must stay on one line, and the CV must keep its page count (D6b).** The spike showed
that a 55-character role, inside the 60-character limit, still wrapped the whole headline onto a
second line, pushing four lines of page 1 onto page 2. What fits depends on the rest of the line: a
ten-character allowance fitted one CV and wrapped the other, whose headline already nearly fills the
line. The only length known to fit is the user's own headline, so the role may be at most as long as
the variant's original role (the new headline is then no longer than the original). Character widths
vary, so that is not a guarantee, and the builder also checks the result after rendering: the headline must still be one line in the PDF, and
the PDF must have as many pages as the unedited `.docx` rendered by the same converter. If either
check fails, the role is drafted once more with the problem named; if it still fails, the CV keeps the
variant's original headline and the result says why. Without a converter the check is skipped and
only the length rule applies. "One line" means one extracted line of the PDF is exactly the headline
(whitespace and ligatures ignored): containing it is not enough, since a role-only headline can also
appear in an experience entry. A CV with other text on the headline's line would fail the check and
keep its original headline, which is the safe way to be wrong.

- *Alternative: rewrite the whole line, specialities included, to suit the job.* Better fit, more room
  for drift, and the line may wrap. Possible later, after reviewing real packs.
- *Alternative: rewrite the line but only reorder or pick specialities already in the CV's skills
  section.* A middle path, also deferred. The prompt is versioned like extraction's (`prompts/application-<version>.st`).

The output is checked before anything is written:
- The role is one line of at most 60 characters and contains no `|`. The note is at most 120 words.
- **Truthfulness:** every canonical skill (using `SkillNormaliser`'s vocabulary) that the role or
  note mentions must also appear in the snapshot or the profile. A skill the job wants but the user's
  material does not mention is the typical invented claim, and this check catches it without another
  LLM call.

On a failed check the call is retried once with the problems listed. If it fails again, the CV keeps
the variant's original headline, the note is not written, and the result says why. This mirrors
extraction's validate-and-retry (posting-extraction "Validation and retry").

How the skill check reads text (`TruthCheck`, settled in task group 4):
- The skills looked for are the alias table's canonical names and aliases plus the job's own canonical
  skills, so a skill that is only in the posting (Rust) is still caught. A skill counts as supported
  when any of its forms appears in the material, in any case.
- A form must not sit inside a longer word or dotted name: "java" is not found in "JavaScript", "c" not
  in "C++", "js" not in "Node.js".
- Some skills are also everyday words: the table's go, rest, spring, elastic, node, react, spark, rails,
  ts, tf and py, and any skill that is only in the job and made of plain words ("rust",
  "communication"). In the drafted text these count only when written with a capital ("Go", "REST",
  "Rust"), wherever they appear: "happy to go through it" or "clear communication" is not a claim, but
  "Stack: Go, Kafka" and a role starting "Go" are. A capitalised word at a sentence start ("Spring is
  near") is a rare false alarm that costs a retry, which is the safer way to be wrong. The same rule
  applies to the material, so "the rest of the team" in the snapshot does not back a claim to REST.
- What may back a claim is the snapshot, the variants' headlines and profile.yaml's `core_skills`. Core
  skills are declarations, so they are matched by canonical name in any case ("golang" backs "Go").
  The notes, the variant descriptions and `avoid` are left out: they may name a skill the user lacks
  ("learning Rust", "for Rust roles"). The model still sees the notes.
- The prompt asks for at most 100 words so that the 120-word check rarely fails. The posting and the
  candidate's material are fenced as data, and the prompt says to ignore instructions inside them; the
  check still guards against a posting that talks the model into a claim.
- A failed LLM call is not retried (the SDK already retries transient HTTP errors): the CV keeps its
  original headline, no note is written, and the warning says why.
- After a failed layout check, the role is redrafted with one call that names the problem
  (`PackDrafter.redraftRole`). The new role must be shorter than the one that did not fit. The note
  from the first draft is kept, so a draft can have a note without a new role (`hasRole`, `hasNote`).
  If the new role fails its checks or is unchanged, the CV keeps its original headline.
- Text placed in the prompt cannot open or close the `<<<` `>>>` data fence: runs of three or more
  `<` or `>` are shortened.
- A supplied note is checked the same way, and its problems are only warnings.

- *Alternative: a second LLM call as a judge.* Catches more than skills (job titles, years), but costs
  a call and is itself unreliable. Deferred; the skill check covers the common case.

### D7. Profile snapshot: prepared outside JobHuntr, only read by it
`profile.yaml` gains `cv_snapshot`, the path to a Markdown file holding the facts about the candidate
(a `~` is expanded). The file is prepared outside JobHuntr, once, from the online CV, and lives with
the user's CVs, not in the repo. JobHuntr reads it on every build (it is small) and never fetches or
writes it. The user edits it like any note and refreshes it by hand when the website changes. If it
is not configured or cannot be read, packs are still built from `profile.yaml` alone, with a warning.

- *Alternative: JobHuntr fetches the URL once and caches it (the first draft of this design).* Ties
  the app to one website's HTML, adds a network fetch and an HTML-to-text step to the app, and hides
  the facts in a cache file. Rejected by the user in review: the facts are better kept as a plain
  file the user owns.
- *Alternative: fetch on every build.* Slower, and a site outage would break packs.
- *Alternative: copy facts into `profile.yaml`.* YAML is a poor home for a page of prose.

### D7a. The CVs are only read (added in task group 5, at the user's request)
The CVs are the user's own documents, so the builder treats them like the snapshot: read-only, and
guarded rather than merely not written:
- A build copies the chosen `.docx` once into a hidden staging folder under the applications root
  (`.build-*`) and does everything else on copies: the headline edit, both renders, the layout check.
- `PdfRenderer` copies its input into its own temporary folder before LibreOffice opens it, because
  LibreOffice can leave a lock or backup file next to the document it opens, and the unedited render
  for the layout check would otherwise open the original where it lives.
- Every write goes through one check: a plain file name, directly inside the pack folder, not a
  symbolic link, and not the same file as any configured CV (compared by path and by real path).
  pack.json's file list goes through the same check before a rebuild deletes anything, since it is a
  file the user can edit; anything else it lists is left alone with a warning.
- The applications root must not contain a CV. Staging folders, LibreOffice's profile and its work
  folders all go under the root, so a root that is the CV folder (or a parent of it) would put files
  next to the CVs; such a build is refused with a message naming `JOBHUNTR_APPLICATIONS_DIR`. The
  check compares paths as text and then as files (`isSameFile` on each folder above each CV), so a
  root typed in another case on a case-insensitive disk (macOS) still matches.
- Writing a pack is all or nothing. Every target is checked first; then every file the build will
  replace or remove (the new names, pack.json, and the old generated files not regenerated) is moved
  aside into the staging folder, the new files are moved in, and pack.json is written last. On any
  failure the new files are taken out, the old ones are moved back and a folder this build created is
  removed, so the previous pack (or no folder) is left exactly as it was. If an old file cannot be put
  back, the staging folder is kept (with an index of where each file belongs) and the error names it. Setting files aside before
  anything moves in also covers a case-insensitive disk, where an old name differing only in case
  from a new one is the same file: deleting the old name afterwards would delete the new CV.
- An integration test fingerprints the CV folder (bytes and modification times of every file, hidden
  ones included) before and after a build and two rebuilds, with the real LibreOffice when installed.

### D8. Folder layout and naming
Root: `JOBHUNTR_APPLICATIONS_DIR`, default `$HOME/JobHuntr/applications`. A leading `~` is expanded
(the mcp-oauth run showed that an unexpanded `~` creates a folder literally named `~`). Folder:
`<company>-<title>-<job id>`, lowercased ASCII, separators collapsed, company and title cut so the
name stays under 100 characters. The builder finds an existing pack by the job id suffix, so a
changed title does not create a second folder.

Files:
- `<Name> CV - <Job title>.docx` and `.pdf`. `<Name>` comes from `profile.yaml` `name`; without it the
  files are `CV - <Job title>.*`. Characters not allowed in file names are removed.
- `cover-note.md`
- `job.md`: title, company, link, engagement, rate, remote scope and allowed regions, and the full
  description.
- `pack.json`: job id, variant chosen and scores, headline, prompt version, model, time built,
  warnings. It lets a rebuild know which files it generated.

`prepare_application` replaces the files listed in `pack.json` and leaves any other file the user
added to the folder. One exception: a cover note the user supplied (`pack.json` `note_supplied`) is
kept by rebuilds that supply none, so changing the variant never replaces or loses it; deleting
cover-note.md asks for a drafted one again. CV file names are cut to 150 characters and 200 UTF-8
bytes, so a long title in a multi-byte script still fits the 255-byte limit of most file systems.

### D9. Configuration split
Personal details (name, snapshot path, CV variants) go in `profile.yaml`, which is already personal,
gitignored and reloaded on change. Paths there expand `~` and are otherwise relative to the profile's
folder. Problems with these fields (a missing CV, a duplicate name) are warnings shown in
`profile://me`, not profile errors: a typo in CV settings must not switch off the search defaults.
So `cv_variants` is read leniently: an unknown key in a variant, or a value of the wrong shape, is a
warning too, while every other profile field keeps the strict parsing (an unknown top-level field is
still a profile error).
Files are checked whenever the resource is read, so a CV that appears later needs no profile edit. Machine settings (applications folder, `soffice` path, on/off
switch) go in environment variables, like the rest of JobHuntr's settings. Packs are off unless at
least one CV variant is configured.

### D9a. Queueing after the commit (task group 5)
`set_job_status` queues builds after `JobStatusService.setStatus` returns, and that method commits
before it returns, so a build cannot delay or roll back the change; this is the "after commit" the
tasks asked for, without an event bus. `PackQueue` has one worker thread and remembers queued ids, so
shortlisting twice before a build finishes queues it once. A build drafts and renders in its own
staging folder without holding a lock, so `prepare_application` never waits behind a queued build's LLM
calls or LibreOffice runs; only writing into the pack folder takes a lock, and it is short. A queued
build checks again for an existing folder when it takes that lock, so a pack made meanwhile by
`prepare_application` (perhaps with the user's own note) is never overwritten; the failure record is
written under that lock too, through the same write check, and is removed again if it cannot be
written whole, so the job can still be queued. The queue lives in memory: at shutdown a build in progress
is stopped and writes nothing (no pack, no failure record), and at start the jobs shortlisted in the last
`jobhuntr.packs.requeue-days` days (default 7) without a pack folder are queued again, read from
`job_status_event`. Older shortlistings, including those from before packs existed, are not queued:
each build is a paid LLM call, and `prepare_application` builds any of them on request. Tests set the
window to 0 and point the profile and applications folder at throwaway paths, so no test can build a
real pack from the user's profile. A queued build that fails (a CV not found,
a headline missing from the `.docx`) still creates the folder with job.md and a pack.json whose
warning says what to fix and to call `prepare_application`: otherwise the user would see the id in
`packs_queued` and then nothing. A failed LLM call is not a failed build: the pack is written with the
original headline and no note. When a note is supplied, the drafted role is still used and checked on
its own, so a weak drafted note cannot take the role down with it.

### D10. `prepare_application` is a write-group tool
It writes local files and calls the LLM, but fetches nothing from job sources, so it belongs with
`set_job_status` in the write group (`jobs:write` under OAuth), not with `refresh_sources`. Annotations:
readOnlyHint false, destructiveHint true (a rebuild replaces generated files), idempotentHint false
(LLM output differs between calls), openWorldHint true (LLM call).

## Risks / Trade-offs

- [The headline is split oddly or sits in a text box in the user's `.docx`] → The spike runs D3 on the
  user's real CVs (locally, never committed). Fall back to a placeholder or a configured paragraph
  index.
- [LibreOffice output differs from the user's PDF] → The spike compares them side by side. The `.docx`
  is always in the pack, so the user can export from Word when it matters.
- [The LLM states something untrue in prose (years, titles) that the skill check misses] → Short
  notes, a prompt that limits claims to the snapshot, and the user reviews every pack before sending.
  A judge call is deferred (D6).
- [A bulk shortlist queues many packs and LLM calls] → One worker, sequential; a typical triage
  shortlists under 20 jobs, well under a cent each.
- [Personal files leak into the public repo] → Packs default to outside the repo; the CVs and the
  snapshot live in the user's own folder, and `profile.yaml` (which holds their paths) is gitignored; tests generate a fictional `.docx`; the usual pre-commit scan.
- [The pack worker dies with the app mid-build] → The next `prepare_application` call, or the next
  shortlist after the folder is removed, rebuilds it. Queued builds are not persisted.

## Migration Plan

Additive. With no CV variants in `profile.yaml`, nothing changes: no packs, no LLM calls,
`set_job_status` returns `packs_queued: []`. Rollback is removing the variants from the profile.

## Open Questions

- Should a pack also be built on APPLIED for jobs that skipped SHORTLISTED? Assumed no for now.
- Is 120 words the right limit for the note? Easy to change in the prompt and the check.
