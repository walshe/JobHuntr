## Context

`job_posting` has one row per raw document (`raw_document_id` unique). Postings are written by
`PostingStore.upsert` after extraction, which keeps id, status and first_seen_at on re-extraction.
Search (`SearchJobsService`) and `get_job` (`GetJobService`) read `job_posting` directly; status changes
go through `JobStatusService`.

## Goals / Non-Goals

**Goals:** one job per real opening in search and triage; status set once covers every copy; no data
loss; existing duplicates linked.

**Non-Goals:** see the proposal.

## Decisions

### D1. Link, don't merge rows
A copy keeps its own row (its source link, description and extraction) and points at its job with
`duplicate_of`. A job has `duplicate_of` null. Links are one level deep: a job's copies never have
copies. *Alternatives:* merging rows into one (loses each copy's link and posted date, hard to undo);
collapsing only in search (status stays per copy, so reposts of a dismissed job come back).

### D2. A stored match key
`match_key` is computed when a posting is written:
- with a company: `c:` + normalised company + `|` + normalised title + `|` + engagement;
- without one: `d:` + normalised title + `|` + engagement + `|` + a hash of the normalised description.

Normalising: lower case; a leading source category tag from a fixed list ("(IT)", "(Engineering)", …,
so "(Senior)" stays) and gender markers ("(m/w/d)", "(m/f/d)", "(f/m/x)", "(h/f)" and similar)
removed; "#" and "+" turned into words (so C#, C++ and C differ); anything else that is not a letter or
digit removed, after Unicode normalisation (NFKC), so accents written either way agree. Gender markers
also cover square brackets, Dutch "(m/v/x)", Spanish "(h/m)" and word forms such as "(m/w/div)",
"(gn)" and "(all genders)". The description hash uses the same normalisation, keeping words apart.
Word gaps in the company and title are removed on purpose, so "Back-End" and "Backend" agree; a
collision such as "AB Consulting" against "ABCon Sulting" needs the same title and engagement as well,
and is accepted. A placeholder company ("unknown", "Confidential …", "Stealth …", "Our client …", "Various") counts as no company,
and a posting with neither a company nor a description gets no key, so it never matches: its title
alone cannot tell jobs apart. Wrongly merging two jobs hides one of them, so the rule errs towards
keeping postings apart. The key is indexed, so matching is one lookup. *Alternative:* computing it in SQL at
query time: the rule is easier to test in Java and the same code serves the migration.

### D3. Linking happens when a posting is written
On insert, and on re-extraction when the key changes, the group of the new key is *regrouped*: one
posting with that key becomes the job and the rest its copies. When the key changed, the group it left
is regrouped too, so the posting's former copies are re-homed by their own key and links stay one
level deep. One rule picks the job everywhere (here and in the backfill): a posting already triaged
(status other than NEW, the most recent change winning), otherwise the earliest first seen. So linking
never hides a shortlisted or dismissed job behind a NEW one. A transaction advisory lock serialises
linking, so two copies written at once cannot both become the job.

### D4. Status lives on the job; copy ids resolve
`search_jobs` filters `duplicate_of is null`. Filters and the row use the job's own fields: a copy
extracted differently (another region list, say) does not make its job match. Copies always carry their
job's status: `set_job_status` sets it on the job and its copies (events on the job only) and linking
gives a new copy its job's status, so an old status of a copy can never take over its job. Status
changes take the linking lock, and so does extraction, before either touches a row: the opposite order
could deadlock. Packs are found under any posting of the job, since a pack built before linking is named
after its posting, and the history is that of all the job's postings. `listings` = 1 + number of copies
that still describe a job. `get_job`,
`set_job_status` and `prepare_application` first resolve a copy's id to its job, act on the job and
report the id as the caller gave it (so a batch result still lines up with its input).

### D4a. Closed listings and postings that leave
A *closed* listing (its source stopped describing a job) stays in its group, but is never the job while
the group has a live posting. Its status still counts, so the live posting that takes over keeps the
status, and the history, the pack and the old id stay with the job. *Alternative:* taking it out of the
group (tried first): the job then lost its history and pack, and a second paid pack could be built.

A posting whose key changes takes along only the decisions made on it. A copy that leaves, and the copies
a job leaves behind, go back to the last status set on them (NEW if none): an inherited status could
otherwise dismiss a job the user has never seen. A job that leaves keeps its status and takes its closed
listings along. A closed listing that leaves with the group's latest decision (its page now describes
another job) resets the postings it leaves behind in the same way. Rebuilding a pack found under a copy
renames its folder after the job, so a copy that leaves later does not take the job's pack. The cost is that a former copy of a dismissed job can show up once as NEW.

### D5. Backfill in a Java migration step, not SQL
The match key needs the Java normaliser, so a startup step keys every posting that has no key and
regroups the keys it touched, by the D3 rule. It works only on postings without a key, so after the
first startup it has nothing to do (no bookkeeping table). Postings extracted after the upgrade but
before the backfill runs are in the regrouped groups too, so an older triaged posting still wins.
The step also repairs, at every startup, links made by an earlier version (postings of one job with
different statuses, where the latest change on any of them wins; closed listings hiding live ones); once repaired, it finds nothing.
Flyway V2 only adds the columns and indexes.

## Risks / Trade-offs

- A company that posts two different openings with the same title and engagement (for example two
  identical contractor roles in two teams) becomes one job. The same holds for a recruitment agency
  posting under its own name for two clients: chosen on purpose (agency groups are 7 of 86 on the
  current data, with 53-97% of their description words shared, and requiring the same text would drop
  them all). The listings show both links, so the user
  can still see them; the status covers both.
- Status changes are recorded on the job, not on the id the caller gave. If a closed listing's job passes
  to a copy, the status is then changed through the old id, and the old listing later reopens as a
  different job, it returns with its status from before that change. Accepted: the chain is unlikely, and
  recording the given id needs a schema change.
- Postings without a company and with slightly different descriptions stay apart, so a few duplicates
  remain.
