## Context

`extract-v3` (change rss-full-item-content) passes the item's short feed fields to the model as hints and has a WWR rule. While labelling eval items we found that WWR's `region` field says "Anywhere in the World" on postings that say "US based applicants only". The rule therefore says to take eligibility from the text and use `region` only as a fallback.

The re-extraction showed what that rule missed. The WWR item XML also has a per-posting `<country>` (e.g. `🇬🇧 United Kingdom of Great Britain and Northern Ireland`; sometimes several countries; sometimes empty), and the description starts with `Headquarters: <location>` (e.g. "Remote - United States", "Remote, Canada", "Chile, Remote", "Poland - Remote"). Of the 19 WWR postings marked WORLDWIDE, at least 16 have a country in one of the two. The model treats "Headquarters" as the employer's office and the `country` hint as less trustworthy than text that never mentions location.

The response is parsed by Spring AI's `BeanOutputConverter<ExtractedPosting>`. An enum value outside the set (`ratePeriod: "UNKNOWN"`) throws `InvalidFormatException`. The retry sees the error, but the model repeated the value both times on 2 documents, neither of which states a rate.

## Goals / Non-Goals

**Goals:**
- WWR postings with a stated country or Headquarters location are REGION_RESTRICTED to it.
- An out-of-set enum value never by itself fails a document.
- Both are covered by tests, and the WWR rule by eval items.

**Non-Goals:**
- Location rules for other sources (JobServe, Jobicy and Himalayas eligibility looked right in spot checks).
- Changing the posting schema or the scoring.

## Decisions

### D1: The WWR location comes from `country` first, then the Headquarters line
The rule in `extract-v4`, for source `weworkremotely`:
1. If the `country` feed field names one or more countries, they are the allowed regions.
2. Otherwise, if the "Headquarters:" line names a country or US state together with "Remote", that country.
3. The job text can override only to be more specific (e.g. a list of US states, still REGION_RESTRICTED [US]) or to say explicitly that any country is fine. "Remote" alone is not that.
4. `region: Anywhere in the World` is ignored when 1 or 2 applies.

*Update during implementation:* with the prompt rule alone, Gemma still marked the GitLab item WORLDWIDE in 1 run of 2. Its text has company-wide boilerplate ("GitLab hires new team members in countries around the world"). The prompt now says such statements don't count, and `BoardLocation` also enforces the `country` field in code. When the model answers WORLDWIDE or UNCLEAR for a WWR item whose `country` names countries, the scope becomes REGION_RESTRICTED to them, with a warning. The flag emojis in that field encode the ISO code directly (🇬🇧 = G, B), so no name table is needed. Plain English names are matched as a fallback. The Headquarters line stays prompt-only, because its wording varies too much to parse safely.

*Alternative considered first: do it all in code* (parse `country`, map names to ISO codes, overwrite `allowed_regions`). It is more deterministic, but it bypasses the model where the text is genuinely more specific. It also needs a name-to-code table for flag-prefixed country names. Keep it in the prompt, measured by the eval, and revisit if the eval or spot checks show the model ignoring the rule.

*Risk:* for some companies the Headquarters line may really be the office (e.g. "Headquarters: Elvoro", which is the company name). The rule applies only when the line includes "Remote" or the `country` field agrees, so a bare company or city name doesn't restrict.

### D2: Clean enum values before conversion, rather than relaxing Jackson
Before `converter.convert`, read the JSON as a tree. For each enum field (engagement, workMode, ratePeriod, rateConfidence, remoteScope), a value not in the enum (case-insensitive match accepted and upper-cased) is replaced: engagement and workMode become `UNKNOWN`, and the others become null. Each replacement appends a warning such as `ratePeriod "UNKNOWN" not allowed; treated as not stated` to `warnings`. The existing validation then runs as before. For example, a rate with a null period still fails with "a rate needs currency and ratePeriod" and gets the retry, so real errors are not hidden.

*Alternative: `READ_UNKNOWN_ENUM_VALUES_AS_NULL` on the converter's mapper.* It is simpler, but it loses the warning and would make engagement and workMode null rather than UNKNOWN.

### D3: Version bump and re-extraction
`PROMPT_VERSION = "extract-v4"`. Re-extraction stays opt-in (`JOBHUNTR_REEXTRACT=true`), run once after merge.

## Risks / Trade-offs

- [The WWR prompt rule is ignored sometimes] → the eval items cover both variants. After re-extraction, check that no WWR posting with a non-empty `country` is WORLDWIDE.
- [The enum clean-up hides a systematic model error] → the warnings are stored with the posting and can be counted.
- [3 more eval items are still a small sample] → it's the same trade-off as before. The finalists are run more than once.

## Migration Plan

Merge, then start once with `JOBHUNTR_REEXTRACT=true`. Rollback is reverting the prompt version and re-extracting again. Raw documents are unchanged.

## Open Questions

- None blocking. If the model still ignores the `country` field, D1's code alternative is the fallback.
