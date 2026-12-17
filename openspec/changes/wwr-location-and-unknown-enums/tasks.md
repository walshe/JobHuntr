## 1. Enum clean-up

- [ ] 1.1 In `LlmExtractor`, before conversion, replace out-of-set enum values (engagement, workMode → UNKNOWN; ratePeriod, rateConfidence, remoteScope → null), accepting case-insensitive matches, and add a warning per replacement
- [ ] 1.2 Tests: `"ratePeriod": "UNKNOWN"` with no rate is stored with a warning and no retry; a lowercase valid value is accepted; a rate with a null period still fails validation and retries

## 2. Prompt extract-v4

- [ ] 2.1 Create `prompts/extract-v4.st` from v3 with the WWR location rule (design D1) replacing v3's WWR region sentence
- [ ] 2.2 `PROMPT_VERSION = "extract-v4"`; update `LlmExtractorTest` references

## 3. Eval

- [ ] 3.1 Add 3 WWR items to `src/test/resources/eval/extraction/`: one with only a "Headquarters: Remote - United States" line (e.g. Reddit), one with a `country` field (e.g. GitLab UK or Canada), one LATAM (e.g. Sezzle)
- [ ] 3.2 Hand-label them in `labels.json`
- [ ] 3.3 Run the eval with Gemma 4 26B (at least twice) and Mistral Small 3.2; it must pass the unchanged marks; update the README Evals section (count, latest results, lesson learned)

## 4. Verify and roll out

- [ ] 4.1 Full test suite
- [ ] 4.2 After merge, run once with `JOBHUNTR_REEXTRACT=true`; check that no WWR posting with a non-empty `country` field or a "Headquarters: …Remote…" country is WORLDWIDE, and that no document fails on an enum value
