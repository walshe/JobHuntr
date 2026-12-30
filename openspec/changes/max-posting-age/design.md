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

### D5. A renewed listing gets its newer date
Sources move the posting date when an employer renews an advert, but the content hash leaves the date out so
that a renewal costs no extraction. The date is therefore updated on its own when the listing is seen again,
and only ever forward. *Alternative:* adding the date to the hash: every renewal would be a paid extraction.

### D6. At most 60 days
Older postings are rarely open, and an unbounded number could give a date the database can't hold.

## Risks / Trade-offs

- Some employers renew old adverts automatically, so those keep showing.

- An old posting can still be open. `max_posting_age_days: 0` in a search shows everything.
- An undated posting that was already old when first stored looks newer than it is.
