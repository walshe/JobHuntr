## Context

Extraction runs after each source's fetch (`ExtractionService.afterFetch`), with a small thread pool.
The OpenAI SDK used by Spring AI retries 429 and 5xx itself, then throws `OpenAIServiceException`
subclasses carrying `statusCode()`; network failures are `OpenAIIoException`. Today any exception from
the call becomes a retryable outcome and the document stays PENDING with "temporary, will retry".

## Goals / Non-Goals

**Goals:** say clearly when the key, credits or model setting is wrong; stop paying for (or waiting
on) calls that cannot succeed; keep documents ready for the run after the fix.

**Non-Goals:** see the proposal.

## Decisions

### D1. Classify by HTTP status, found on the exception or its causes
401, 402, 403 and 404 are settings errors. The status comes from the nearest `OpenAIServiceException`
in the cause chain, so a wrapper Spring AI adds does not hide it. Everything else stays temporary.
*Alternative:* matching the message text ("API key expired"): brittle and provider-specific.

### D2. Stop for the whole run, not just the source
A settings error is not specific to a document or a source, so once one is seen, documents not yet
started are skipped for every source in that run. Calls already in flight finish. The run's errors get
one line per source that had documents left, naming the problem, the fix and how many documents stay
PENDING. A run started after the fix extracts as normal.
*Alternative:* stop per source only. Each later source would make one more failing call and repeat the
same message.

### D3. Documents stay PENDING
The documents are fine; the setting is not. Marking them FAILED would hide them until a re-extraction.
Their stored error is replaced with the settings wording, so `raw_document.error` no longer claims the
problem is temporary.

### D4. One wording, shared
A small helper (`LlmFailure`) gives the classification and the message, for extraction and for
application-pack drafting, so the two never describe the same key problem differently.

## Risks / Trade-offs

- A 404 caused by a temporary OpenRouter routing fault would stop one run. The next scheduled run
  tries again, so the cost is a delay, not lost documents.
- The key is read at startup, so the message says to restart; re-reading it is deferred.
