## Why

Extraction builds its input for an RSS item from `<title>`, `<pubDate>` and `<description>` only. That
works for JobServe and We Work Remotely, which put the whole job in `<description>`. Other good remote
boards don't. Himalayas and Jobicy put the full job text (about 3,300–3,800 characters) in
`<content:encoded>` and leave `<description>` short or empty. Added as they are, their postings would
be extracted from little more than a title. Feeds also carry structured fields that extraction
throws away, such as WWR's `<type>` (Full-Time/Contract) and `<region>`, Jobicy's job type, location
and salary, and Himalayas' location and timezone restrictions. Those fields are exactly the
engagement, eligibility and rate facts that search and triage depend on.

Jobicy also has a developer-contract feed (`job_categories=dev&job_types=contract`, 129 items when
checked on 2026-12-17). That's a better match for remote contract work than any current source
except JobServe.

## What Changes

- **Full item text:** extraction input for an RSS item uses `<content:encoded>` when the item has
  one, and falls back to `<description>` otherwise.
- **Feed fields as hints:** the item's other short child elements (e.g. `type`, `region`, `country`,
  `skills`, `job_listing:job_type`, `job_listing:salary_min`, `himalayasJobs:locationRestriction`)
  are passed to extraction as `name: value` lines before the text. This is how Remotive's structured
  fields are already handled. Noise (media, logos, guid, link) is left out, and there's a length cap.
- **Change detection:** the RSS content hash also covers `<content:encoded>` when present, so edits
  to the full text are detected. Hashes of items without it are unchanged.
- **Occasional in-person days count as REMOTE:** postings that ask for in-person days at most about
  monthly are classed REMOTE (with a warning), not HYBRID, and WWR gets a source rule like Remotive's.
  10 of the first 45 WWR postings were classed HYBRID for this reason and hidden from REMOTE search.
- **Prompt version:** it goes to `extract-v3` (and tells the model that feed fields are the board's
  own metadata), so stored documents can be re-extracted with the richer input.
- **New sources (config only):** Jobicy's developer-contract feed as an RSS source, on by default,
  overridable or turned off with an environment variable. Himalayas is also added, on by default only
  if a developer-only feed URL exists; otherwise it's off until one is configured. The README notes
  each board's attribution request.
- **Eval dataset:** about 6–8 hand-labelled items from We Work Remotely, Himalayas and Jobicy join
  the extraction golden dataset, so extraction on the new sources is measured. Pass marks stay as
  they are.

## Capabilities

### New Capabilities

(none)

### Modified Capabilities

- `source-ingestion`: the RSS feed connector's content hash covers `<content:encoded>` when present.
- `posting-extraction`: extraction input for RSS items uses the full item text and the feed's
  structured fields.

## Impact

- `ExtractionInput.rssItem`: full text from `content:encoded`, plus `name: value` hint lines.
- `RssConnector`: content hash input includes `content:encoded` when present.
- `LlmExtractor.PROMPT_VERSION` → `extract-v3`, with a new `prompts/extract-v3.st`.
- `application.properties`, `.env.example`, README: Himalayas and Jobicy sources.
- `src/test/resources/eval/extraction/`: new labelled items; `labels.json` updated.
- Tests: `ExtractionInputTest`, `RssConnectorTest` (hash), plus a fixture with `content:encoded`.
- Operational: after deploying, run once with `JOBHUNTR_REEXTRACT=true` to re-extract stored
  documents with `extract-v3` (about $0.20 for the current ~700 documents with Gemma 4 26B).

## Non-goals / Deferred

- **Cross-source duplicate detection.** The same job on several boards still becomes several
  postings. That's a separate change, and more important once these sources are added.
- **Atom feeds** (`<entry>` instead of `<item>`): none of the chosen boards need them.
- **Following item links** to scrape the full page when a feed only has a teaser (e.g.
  RemoteFirstJobs): it raises terms-of-service and robots.txt questions, and isn't needed for the
  chosen boards.
- **Per-source field mapping** (e.g. reading Jobicy's salary fields directly into rate_min/rate_max
  without the LLM): hints go through extraction, and the LLM stays the single place that decides.
- **Other boards from the survey** (RemoteOK JSON API, NoDesk, Python.org): not a good fit for now.
