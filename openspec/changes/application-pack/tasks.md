## 1. Spike: edit the user's real CVs and render them (design D3, D4)

Run locally on the user's real `.docx` files. Never commit them, their copies or the output. Record
findings in `spike-notes.md` without personal content.

- [x] 1.1 Throwaway code: open each of the user's two `.docx` CVs with Apache POI, list where the headline paragraph sits (body, table, header, text box) and how many runs it has
- [ ] 1.2 Replace the headline as D3 describes (first run keeps its formatting, other runs emptied) and open the result in Word or LibreOffice: is the layout unchanged?
- [ ] 1.3 Convert the edited copy with `soffice --headless --convert-to pdf` and compare it side by side with the user's own PDF (fonts, spacing, page breaks, links)
- [ ] 1.4 Try one Java-only converter (e.g. docx4j export) on the same file and compare
- [x] 1.5 Prepare the profile snapshot outside JobHuntr: the online CV as Markdown, saved next to the CVs (done 2026-12-25; JobHuntr only reads it, design D7)
- [ ] 1.6 Decide: text matching or placeholder for the headline; LibreOffice or Java for the PDF. Update design D3, D4 and the specs if the decisions change

## 2. Profile fields

- [ ] 2.1 Add `name`, `cv_snapshot` and `cv_variants` to `CandidateProfile`, with `~` expansion for docx paths
- [ ] 2.2 Report CV variants, and missing docx files, in the `profile://me` resource
- [ ] 2.3 Tests: variants parse, missing file reported, profile without the new fields unchanged

## 3. Pack building blocks

- [ ] 3.1 Add Apache POI; a test helper that generates a fictional `.docx` with a headline split across runs, a table and a header
- [ ] 3.2 `HeadlineEditor`: copy, find, replace, keep formatting; fail with variant name and text when not found. Tests per the spec scenarios, including "no other content changes"
- [ ] 3.3 `PdfRenderer` per the spike decision, with `JOBHUNTR_SOFFICE` and the PATH / app bundle lookup; a missing converter gives a warning, not a failure. Test the missing-converter path; skip the real conversion when no converter is installed
- [ ] 3.4 `ProfileSnapshot`: read the file named by `cv_snapshot` on each build; warn and carry on from profile.yaml when it is unset or unreadable. Never writes it. Tests with a fictional snapshot
- [ ] 3.5 `VariantChooser`: embeddings of description and headline against the posting embedding; requested variant wins; one variant always chosen. Test the agentic-vs-AI scenario with the real local embedder
- [ ] 3.6 `PackFolder`: root from `JOBHUNTR_APPLICATIONS_DIR` with `~` expanded, folder naming and length limit, lookup by job id suffix, file names with the profile name, `job.md`, `pack.json`. Tests per the naming scenarios

## 4. Drafting and the truthfulness check (design D6)

- [ ] 4.1 Prompt `prompts/application-v1.st` and a `PackDrafter` returning `{headline, cover_note}` through the existing OpenRouter chat client
- [ ] 4.2 `TruthCheck`: canonical skills in the output must appear in the snapshot or profile; length limits. Retry once with the problems; then fall back to the original headline and no note. Tests with a stubbed model, including the Rust scenario
- [ ] 4.3 Supplied notes: written as given, check reports warnings only

## 5. Wiring

- [ ] 5.1 `PackBuilder` combining 3 and 4; `prepare_application` replaces only the files listed in `pack.json`
- [ ] 5.2 Event on a transition to SHORTLISTED, published after commit; one background worker; skip existing folders; packs off when no variants. `set_job_status` returns `packs_queued`
- [ ] 5.3 `prepare_application` MCP tool (write group, annotations per D10), with input errors per the spec. Under OAuth it needs `jobs:write`
- [ ] 5.4 Integration tests: shortlisting builds a pack (stubbed model, fictional CV); retry queues nothing; existing pack kept; build failure leaves the status SHORTLISTED; rebuild with another variant keeps user files

## 6. End-to-end and docs

- [ ] 6.1 Manual run with the user's real CVs: shortlist two jobs (one AI, one agentic) from Claude Code, check the folders, the chosen variants, the PDFs and the notes; then rewrite one note through Claude and `prepare_application`
- [ ] 6.2 README: setting up CV variants in `profile.yaml`, LibreOffice, where packs go, what the truthfulness check does and doesn't catch
- [ ] 6.3 `.env.example`: `JOBHUNTR_APPLICATIONS_DIR`, `JOBHUNTR_SOFFICE`. A commented `cv_variants` example in the profile example, with fictional values
- [ ] 6.4 Scope test: with OAuth on, a `jobs:read` token calling `prepare_application` is refused naming `jobs:write` (extend `McpScopeTest`)
- [ ] 6.5 `openspec validate application-pack`; full test suite green
- [ ] 6.6 Update AGENTS.md: the `application` package, the new env vars, the personal files that must never be committed (CVs, the profile snapshot, packs), and the "Current work in progress" line
