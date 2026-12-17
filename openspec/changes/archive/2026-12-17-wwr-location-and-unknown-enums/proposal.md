## Why

After re-extracting with `extract-v3`, 19 of the 45 We Work Remotely postings are marked WORLDWIDE, and most of them are not: Reddit says "Remote - United States", GitLab "Remote, United Kingdom" or "Remote, Canada", Sezzle "Chile, Remote". WWR gives each posting's location in two places the model currently ignores: a `country` feed field and a "Headquarters:" line at the top of the text, which the model reads as the company's head office. v3's WWR rule makes it worse by telling the model to take eligibility from the text. A worldwide search therefore shows US-only jobs to someone in Europe.

Separately, 2 of about 840 documents fail extraction because the model answers an enum field with a value outside the allowed set (`ratePeriod: "UNKNOWN"`) on both attempts, so a usable posting is lost over a field it never needed.

## What Changes

- Prompt `extract-v4`: for source `weworkremotely`, the `country` feed field and the "Headquarters:" line state where candidates may be. Remote plus a country means REGION_RESTRICTED to that country. The `region` field's "Anywhere in the World" remains a board default that doesn't override them. The job text overrides only when it is more specific or says explicitly that any country is fine.
- Remote scope classification gains a scenario: a specific location stated by the job board restricts allowed regions.
- Enum values outside the allowed set are treated as not stated (UNKNOWN for engagement and work mode, null for the others) with an extraction warning, instead of failing the document.
- Eval: 3 more hand-labelled WWR items showing the pattern (one with only the Headquarters line, one with the `country` field, one LATAM). Pass marks unchanged. README Evals section updated.
- After merge: re-extract once with `JOBHUNTR_REEXTRACT=true`.

## Capabilities

### New Capabilities
<!-- none -->

### Modified Capabilities
- `posting-extraction`: Remote scope classification (job-board location fields restrict allowed regions); Validation and retry (out-of-set enum values are treated as not stated, not a failure).

## Impact

- `src/main/resources/prompts/extract-v4.st` (new); `LlmExtractor.PROMPT_VERSION`.
- `LlmExtractor`: enum values are cleaned up before the response is converted.
- `src/test/resources/eval/extraction/`: 3 fixtures plus `labels.json`; README Evals section.
- Every stored posting gets a new extractor version, so one opt-in re-extraction (about 840 documents, about $0.30 with Gemma 4 26B).
- Out of scope: location handling for other sources, cross-source duplicate detection.
