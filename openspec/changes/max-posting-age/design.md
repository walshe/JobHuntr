## Context

`posted_at` is stored for each posting when the source gives one; Hacker News postings have none. A job can
have several listings (copies), each with its own date.

## Decisions

### D1. Filter at query time
Nothing is dismissed or dropped, so changing the number takes effect on the next search in both directions.
*Alternative:* dismissing old jobs: a repost joins the dismissed job and would stay hidden.

### D2. Only unreviewed jobs age out
A job the user shortlisted or applied to must stay findable however old its posting is.

### D3. The newest listing decides, and first_seen_at stands in for a missing date
A fresh repost shows that the job is open again. A posting without a date is at least as old as the day it
was first stored. *Alternative:* always keeping undated postings: they would never age out.

### D4. Whole days, UTC
With 14, a job posted 14 days ago is shown all day and one posted 15 days ago is not.

## Risks / Trade-offs

- An old posting can still be open. `max_posting_age_days: 0` in a search shows everything.
- An undated posting that was already old when first stored looks newer than it is.
