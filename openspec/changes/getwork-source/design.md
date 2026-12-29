## Context

Checked against the live API on 2026-12-29 (the site describes itself as alpha, so this can change):

- `GET /api/jobs` returns `{jobs, total}`, at most 100 per page whatever `limit` says, with `offset`. `offset` goes up to 200, so one query reaches at most 300 jobs.
  8,503 jobs in all, 1,995 of them remote.
- `country=PL,IL` returns jobs for any of the countries. Repeating the parameter does not: only one counts.
- `region=global` selects worldwide jobs; it is a separate query from the countries.
- List rows have no description. `GET /api/jobs/{id}/` has it (`untrusted_description`), with
  `employment_type`, `countries`, `apply_url` and `last_seen_at`.
- The plain Atom feed returns the newest 50 of all jobs (100 with `limit`), which covered two days.

## Decisions

### D1. JSON API, not the feed
Extraction needs the description for eligibility, engagement and rate. *Alternative:* teach `RssConnector`
Atom: less code, but it would store one-line summaries.

### D2. Regions, not only countries, with the site's remote filter
Searches: each country on its own, then Europe and worldwide, each with `remote=remote`; and each place
again for every listed company, without the work-mode filter. All limited to the roles. A job in several is
stored once, by its id. A search with more than 300 results is split by role; if one role is still too
large, the newest 300 are read and the run reports it.

Countries are searched one by one because the site lists a role posted for several places once per search
(`same_role_other_locations`), as whichever posting it picks. The first load, with Europe searched as a
whole, missed 7 postings for Ireland and 17 for the UK behind a posting for another place.

*Alternatives:*
- Countries only (IE, GB, PL, ...): misses jobs open to "Europe" or "EMEA", which the site does not tag
  with each country. 18 such jobs on 2026-12-29, including a strong Java and Kafka match.
- No place filter: about 2,000 jobs, more than half of a sample open to North America only.
- Judging remote ourselves: over four times the jobs. A sample of 125 not marked remote found the label
  wrong or doubtful almost only at Elastic (a distributed company whose jobs name countries, not offices)
  and Binance (crypto, which the user avoids).

Extraction still judges every job from its text. It is not given the site's `countries` (one job open to
EMEA and Canada had only `CA`) nor an on-site or hybrid label.

### D3. Fetch details only when needed
What the employer states in the list row (title, company, location, work mode, salary) is the hash
input; the publication date, which moves when a posting is refreshed, and the site's own tags are not. Before calling `fetch`, the run asks the store
whether that hash is already stored for the reference; if so it only moves the last-seen times. This
applies to refs without a body, so existing sources behave as before. Cost: an edit to the description
alone, with no change to the row, is missed. *Alternative:* fetch everything each run: over 500 requests,
four times a day, to a small free site.

### D4. Be a polite client
A pause between requests (default 1 s) and a generic User-Agent without personal details. A failed detail
request is reported and that job is retried on the next run, because nothing was stored for it. After an
HTTP 429 (too many requests) no more requests are made in that run.

### D5. Descriptions are data
The API marks employer text as untrusted. It goes through the same extraction as every other source,
which already treats posting text as data. `injection_flag` stays in the raw document.

## Risks / Trade-offs

- The role filter drops jobs the site files under infrastructure, data, security or management, including a
  few that would fit. The list is a setting.
- Other companies may be mislabelled like Elastic. Add them to the list when noticed.
- Some postings are years old (`published_at` 2023) but still open at the employer, so they are kept.
