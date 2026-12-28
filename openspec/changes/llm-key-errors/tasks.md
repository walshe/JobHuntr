## 1. Classification

- [x] 1.1 `LlmFailure`: classify a failed call (settings or temporary) from the nearest `OpenAIServiceException` status in the cause chain, with the shared message (problem, setting to fix, restart). Unit tests for 401 and 402 (settings), 403, 404, 429 and 500 (temporary), a wrapped 401 and a network error
- [x] 1.2 `LlmExtractor`: carry the classification in its outcome; the stored error for a settings error names the problem without "temporary"

## 2. Stopping the run

- [x] 2.1 `ExtractionService`: on the first settings error, skip documents not yet started for the rest of the run (all sources), keep them PENDING, and add one message per source with the number left
- [x] 2.2 The stop message does not count as a failed fetch (run status, last successful fetch); test in `IngestionRunServiceTest`
- [x] 2.3 Tests with a scripted model: an expired key stops the run, reports once per source and leaves every document PENDING; a fixed key extracts them on the next run; a 429 is deferred and the run carries on

## 3. Packs and docs

- [x] 3.1 `PackDrafter`: the drafting warning for a settings error uses the shared wording
- [x] 3.2 README troubleshooting line for an expired key; `openspec validate llm-key-errors`; full test suite green
- [x] 3.3 AGENTS.md "Current work in progress" line
