## Why

When the OpenRouter key expires, every extraction call fails with HTTP 401, and JobHuntr files each
document as "temporary, will retry: LLM call failed: UnauthorizedException: 401: API key expired". The
error is not temporary: nothing changes until the user fixes the key. The run also carries on,
making one failing call for every pending document, and the run summary shows only a count of failed
documents. The user has to read raw_document errors to find out that the key is the problem.

## What Changes

- LLM call failures are classified by HTTP status. **Settings errors** (401 bad or expired key, 402 no
  credits, 403 key not allowed, 404 model not found) are told apart from **temporary** ones (429, 5xx,
  timeouts and network errors, which are retried as now).
- On the first settings error, extraction stops for the rest of the run. The run's errors get one line
  naming the problem and the fix, for example: `extraction stopped: OpenRouter rejected the API key
  (401: API key expired). Fix OPENROUTER_API_KEY in .env and restart JobHuntr; 37 documents stay
  PENDING.`
- Affected documents stay PENDING (not FAILED), so the first run after the fix extracts them with no
  re-extraction step. Their stored error uses the same wording, without "temporary".
- The application-pack warning for a failed drafting call names a settings error in the same words.

## Capabilities

### New Capabilities

### Modified Capabilities
- `posting-extraction`: a new requirement for failed LLM calls: temporary failures are retried in a
  later run; settings errors stop extraction for the run and are reported once with the fix.

## Non-goals / Deferred

- Checking the key at startup with a test call: it would cost a call on every start and still miss a
  key that expires while running.
- Re-reading the key without a restart.
- Treating other 4xx answers (400, 413, 422) differently: they are rare, may be caused by one document,
  and stay "temporary, will retry" as now.
- Clearing the stale "temporary" errors already stored: they are replaced on the next attempt.

## Impact

- `extraction/LlmExtractor` (classification), `extraction/ExtractionService` (stop and report), a small
  shared helper for the wording, `pack/PackDrafter` (warning text).
- No API, MCP schema or database change.
