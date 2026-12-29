## Context

`JobSearch` matches a posting's `allowed_regions` against the country and the region tokens that contain
it (`Regions.covering`).

## Decisions

### D1. A separate field, not a list in home_country
`home_country` also says where the user lives, which triage reads. Keeping it single leaves existing
profiles valid. *Alternative:* a `UK_IE` region token on postings: postings do not say that, and it would
only help this one pair.

### D2. Any-of, by joining the covering tokens
The query matches the union of `covering(country)` for each country: one filter, no extra query.

### D3. The echo keeps its shape for one country
`applied_filters.eligible_for.value` stays a string for one country and is a list for several, like the
other multi-value filters.

## Risks / Trade-offs

- A UK-only posting may still require living in the UK. It is shown, and the user asks.
