## Why

The user now also considers permanent roles when they are remote. The current sources carry few of them.
getwork.dev mirrors developer jobs from about 300 employers' own hiring systems, removes them when they
close, and has a free JSON API with filters for country and work mode. On 2026-12-29 it listed 363 remote
jobs for Ireland, the UK, Poland, Israel, the UAE and Hong Kong together, and 170 worldwide ones.

## What Changes

- New source `getwork`, reading the JSON API: remote jobs in a configurable list of countries
  (default IE, GB, FR, BE, NL, PL, IL, AE, HK), in Europe and worldwide, limited to a configurable list of roles (default backend,
  software, fullstack, ml).
- Jobs of listed companies (default Elastic) are read whatever their work mode, because the site marks
  their country-wide jobs as on-site.
- Full descriptions are requested only for jobs that are new or whose listing changed.
- The usual pipeline follows: stored raw, extracted, linked with copies from other sources, searchable.

## Capabilities

### New Capabilities

### Modified Capabilities
- `source-ingestion`: the getwork connector, and skipping the fetch of listings known to be unchanged.

## Non-goals / Deferred

- Hybrid and on-site jobs. Asking an employer to make an office job remote is worth trying by hand; the
  adverts rarely say it is possible, so they would only add noise here.
- The Atom feed: titles and a one-line summary only, no descriptions, at most 100 entries.
- getwork.dev's MCP server and its signed-in features (profile, saved jobs).
- Changing eligibility. A job open only to people living in Poland or Hong Kong stays out of the default
  search and is found with `eligible_for: PL` or `HK`.
- Kazakhstan (no jobs listed) and Thailand (one remote job).
- Skipping LLM extraction by using the site's own structured fields.

## Impact

- New `ingestion/connectors/GetworkConnector`; `SourcesProperties`, `SourceRegistry`, `IngestionRunService`,
  `RawDocumentStore`, `application.properties`, README.
- First run: about 214 jobs for the countries plus the worldwide and listed-company ones, about 300
  detail requests and extractions in all (roughly $0.25 at $0.8 per 1000 documents).
  Later runs only pay for new and changed jobs.
- No database change.
