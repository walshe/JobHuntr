## 1. Spike: feeds and sources (risk: wrong feed URLs, Himalayas filtering)

- [x] 1.1 Confirm the Jobicy developer-contract feed (`job_categories=dev&job_types=contract`) still returns contract developer items with full text in `content:encoded`, and check whether a Himalayas developer-only or category feed URL exists; record the answers in design.md (D5, Open Questions)
- [x] 1.2 Save one real item from each of Himalayas, Jobicy and We Work Remotely as test fixtures (`src/test/resources/fixtures/http/`), including a Himalayas item with repeated `timezoneRestriction` and a logo URL

## 2. Extraction input

- [x] 2.1 `ExtractionInput.rssItem`: full text from a non-empty `content:encoded`, else `description` (design D1)
- [x] 2.2 Add feed-field hint lines between the header and the text: child elements outside the excluded list, non-empty, ≤ 300 characters, not URLs; repeated names joined with ", "; total ≤ 1,500 characters (D2)
- [x] 2.3 `ExtractionInputTest`: every scenario of the "RSS item extraction input" requirement (content:encoded used, fallback to description, hint lines, joined repeats, noise excluded, cap respected), using the 1.2 fixtures; existing JobServe input unchanged apart from any hint lines

## 3. Change detection

- [x] 3.1 `RssConnector`: append `content:encoded` text to the hash input only when the element exists (D3)
- [x] 3.2 `RssConnectorTest`: an item without `content:encoded` hashes as before (pin a known hash); a change only in `content:encoded` changes the hash

## 4. Prompt version

- [x] 4.1 Add `prompts/extract-v3.st` (v2 plus: the instruction on feed fields — board metadata, follow the job text on conflict and add a warning; a `weworkremotely` source rule like Remotive's; occasional in-person days/travel ≤ ~monthly are REMOTE, regular office days are HYBRID) and set `PROMPT_VERSION = "extract-v3"` (D4)
- [x] 4.2 Update tests that reference `extract-v2` (e.g. `LlmExtractorTest`)

## 5. Eval dataset

- [x] 5.1 Export 6–8 real items (2–3 each from We Work Remotely, Jobicy and Himalayas) into `src/test/resources/eval/extraction/` in the existing fixture format, covering contract/permanent, worldwide/region-restricted and rate stated/not stated (D6)
- [x] 5.2 Hand-label them in `labels.json`, using the existing conventions (lists for ambiguous fields, `rate: null` when none is stated)
- [x] 5.3 Run the eval with the default model (Gemma 4 26B) over the whole dataset; it must pass the unchanged pass marks. Update the README's Evals section (dataset counts and sources, latest results)

## 6. Sources and docs

- [x] 6.1 `application.properties`: `jobicy` RSS source with default URL and `JOBICY_RSS` override; `himalayas` source with `HIMALAYAS_RSS` (default per the 1.1 answer)
- [x] 6.2 `.env.example` and README (env table, sources diagram, attribution note) for both boards
- [x] 6.3 Update the README's "Using it" or Evals notes if the dataset or prompt version is mentioned elsewhere

## 7. Verify

- [x] 7.1 Full test suite passes
- [x] 7.2 Manual: run `refresh_sources` for `jobicy` (and `himalayas` if enabled); check extraction counts and spot-check engagement, regions and rates against the feed fields
- [x] 7.3 After merge: run once with `JOBHUNTR_REEXTRACT=true` to re-extract stored documents with `extract-v3`, then remove it
