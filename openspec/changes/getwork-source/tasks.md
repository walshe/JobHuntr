## 1. Spike

- [x] 1.1 Compare list rows of the same jobs some hours apart: which fields change without the job changing. Fix the hash input (design D3) and record the result here

  Result (2026-12-29): 75 Irish jobs compared 40 minutes apart, no field changed. One job first seen in
  October had that day's publication date, so the date is not part of the hash.

## 2. Connector

- [x] 2.1 `SourcesProperties.Getwork` (enabled, countries, worldwide, roles, extra companies, request spacing), `application.properties`, `SourceRegistry`
- [x] 2.2 `GetworkConnector`: paging and its limit, the queries, detail fetch, pauses
- [x] 2.3 `RawDocumentStore` and `IngestionRunService`: skip the fetch of unchanged listings
- [x] 2.4 Tests with anonymised recorded responses: paging, overlap, failing detail, unchanged and changed listing; other sources unaffected

## 3. Try it and document

- [x] 3.1 First load (paid; the user agreed to load straight into the real database); record counts, not postings

  Result (2026-12-29): 406 jobs in 12 minutes, 405 extracted. It showed that a Europe search hides roles
  posted separately per country (design D2). After the fix, a second run skipped 405 known jobs, added 6 in
  about a minute, and got HTTP 429 for 23 more, after a day of testing against the site: hence the stop
  on 429.

- [x] 3.2 README and AGENTS.md; `openspec validate getwork-source --strict`; full suite green
