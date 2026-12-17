## Context

The generic RSS connector stores each `<item>` as a raw document whose body is the item's XML, so
`<content:encoded>` and every feed-specific element are already in the database. Only two places look
at a narrow slice of it:

- `ExtractionInput.rssItem` builds the LLM input from `title`, `pubDate` and `description`.
- `RssConnector` hashes `title + link + description` to detect changes.

Remotive, by contrast, passes its structured JSON fields to the model as hint lines before the
description, which helps engagement and eligibility.

What the target feeds look like (checked 2026-12-17):

| feed | full text in | useful fields |
|---|---|---|
| JobServe (existing) | `description` | — |
| We Work Remotely (PR #16) | `description` (~7,000 chars) | `type`, `region`, `country`, `state`, `skills`, `category` |
| Himalayas `https://himalayas.app/jobs/rss` | `content:encoded` (~3,800) | `himalayasJobs:companyName`, `locationRestriction`, `timezoneRestriction` (repeated), `category` (repeated) |
| Jobicy `https://jobicy.com/?feed=job_feed&job_categories=dev&job_types=contract` | `content:encoded` (~3,300) | `job_listing:job_type`, `location`, `company`, `category`, `salary_min/max/currency/period` |

The Jobicy URL above returned 129 developer contract items. Himalayas ignored a `?q=` parameter in a
quick test, and its main feed mixes non-tech roles.

## Goals / Non-Goals

**Goals:**
- Extraction sees the full job text for every RSS item, whichever element the feed puts it in.
- Feed metadata reaches the model as hints, through one generic rule with no per-site code.
- Adding Jobicy (and Himalayas, if a developer-only feed exists) stays config only.
- Extraction quality on the new boards is measured by the eval before relying on it.

**Non-Goals:** see the proposal (no cross-source duplicates, Atom, link-following or per-site field
mapping).

## Decisions

### D1. Full text: `content:encoded` when present, else `description`
RSS convention is a summary in `description` and the full body in `content:encoded`.
*Alternative:* take whichever is longer. That's more robust to odd feeds, but less predictable, and
it could pick a long description over a full body that has light markup. No feed we checked needs it.
Both feeds that use `content:encoded` put the whole job there.

### D2. Generic `name: value` hints from the item's other child elements
All child elements except a fixed list (title, link, guid, pubDate, description, content:encoded,
media and image elements) become hint lines. Values that are empty, longer than 300 characters, or
URLs are dropped. Repeated elements are joined with ", ". The total is capped at 1,500 characters.
Namespaced names are kept as written (`job_listing:job_type`), which tells the model which board the
field came from.
*Alternative:* a per-source mapping to known fields. That's more precise, but it needs code for each
board, which breaks the RSS spec's "config only" rule. The LLM handles field names it hasn't seen
well enough.

### D3. Hash: append `content:encoded` only when present
The hash input becomes `title \n link \n description` plus `\n content:encoded` when the element exists.
Items without it (JobServe, WWR) hash exactly as before, so deploying this doesn't mark every stored
item as changed. The new prompt version handles re-extraction instead (D4).

### D4. Prompt version `extract-v3`
`extractor_version` is `prompt version / model`. Changing only the input would leave stored RSS
documents marked current, so re-extraction couldn't pick them up. The prompt therefore becomes
`extract-v3`. It adds one instruction: fields such as `type`, `region` and `job_listing:*` are the
job board's own metadata and usually reliable. When they conflict with the job text, follow the
text and add a warning.
`extract-v3` also adds two rules found by reviewing the first 45 We Work Remotely postings:
- **Source "weworkremotely":** like the existing Remotive rule, every listing is remote, so workMode
  is REMOTE unless the text clearly requires regular office attendance. Its `region` field is *not*
  trusted for eligibility: building the eval items showed "Anywhere in the World" on postings whose
  text says "US based applicants only" (Pinterest, Maven Clinic). Eligibility comes from the text,
  and the field is used only when the text says nothing about location.
- **Occasional in-person days still count as REMOTE.** 10 of 45 WWR postings came out HYBRID for
  wording like "in-person collaboration 1–2 times a month" or "occasional travel", which hides them
  from the default REMOTE search. Offsites, travel or in-person days at most about monthly are
  REMOTE (with a warning naming the requirement). HYBRID means regular office days, e.g. weekly.
  The posting-extraction spec already says REMOTE allows occasional travel (it even has the
  "Remote with occasional travel" scenario that Gemma 4 misses in the eval), so this makes the prompt
  enforce the spec. The spec change only adds "in-person days at most about monthly" and a scenario.

*Alternative:* a separate input version in `extractor_version`. That's more precise, since it would
re-extract only affected sources, but it's extra machinery for a re-extraction that costs about $0.20.

### D5. Sources and defaults
- **Jobicy:** id `jobicy`, default `https://jobicy.com/?feed=job_feed&job_categories=dev&job_types=contract`,
  overridable with `JOBICY_RSS` (empty turns it off).
- **Himalayas:** id `himalayas`. It's on by default only if a developer-only feed URL is found during
  implementation. Otherwise it's documented with `HIMALAYAS_RSS` empty by default, because the main
  feed is mostly off-target.
- **README:** note each board's attribution request. Every posting keeps its link back to the listing.

### D6. Eval items come from real stored documents
Labelled items are taken from documents already fetched (exported from `raw_document` in the
existing fixture format: source, source_ref, url, content_type, body), so the eval tests the real
item XML. The plan is about 2–3 items per board, chosen to cover contract and permanent, worldwide
and region-restricted, and items with and without a stated rate. Labels follow the existing
conventions in `labels.json`.

## Risks / Trade-offs

- **Hints contradict the text** (e.g. WWR `type: Full-Time` on a post that says "6-month contract") →
  the prompt says to follow the text and add a warning. The eval items should include such a case if
  one exists.
- **A feed adds noisy elements** (tracking IDs, long HTML in custom fields) → the 300-character and
  URL filters, plus the 1,500-character cap, bound the damage. Noise only costs tokens; it doesn't
  break extraction.
- **More input tokens per RSS item** → a few hundred at most. That's negligible at Gemma's price.
- **The prompt change shifts accuracy on existing sources** → the full eval (existing 32 documents
  plus the new ones) must pass with the default model before merging.
- **The Jobicy feed changes its parameters** → a failing or empty feed is already reported per source
  without stopping the others.

## Migration Plan

1. Merge. On next start, new RSS items use the new input and hash.
2. Run once with `JOBHUNTR_REEXTRACT=true` to re-extract stored documents with `extract-v3`, then
   remove it.
3. Rollback: revert the change and re-extract again. Raw documents are untouched, so this is lossless.

## Open Questions

- ~~Does Himalayas offer a developer-only or category feed URL?~~ **Settled (spike, 2026-12-17):** no.
  `/jobs/<category>/rss` paths return 403, and `?category=` / `?employment_type=` are ignored (the feed
  still leads with call-centre and customer-service roles). Himalayas ships turned off: the
  `himalayas` source is configured with `HIMALAYAS_RSS` empty by default. The Jobicy
  developer-contract feed returned 129 items, all with `content:encoded`.
- Should Jobicy's non-contract developer feed (`job_categories=dev` alone, about 200 items, mostly
  full-time) be offered as a second, optional feed? The default stays contract-only.
