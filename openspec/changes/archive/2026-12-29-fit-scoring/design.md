## Outcome: not built (2026-12-29)

The spike (D1) missed its bar of 85% of pairs in the right order. Same prompt throughout, temperature 0:

| Method | First 20 jobs | 20 new jobs |
|---|---|---|
| Gemma 4 26B (the extraction model) | 88%, 82% | 77%, 65% |
| Gemma 4 26B, profile text extended after the first set | - | 71%, 73%, 71% |
| Claude Haiku 5.5 | 75% | - |
| Mistral Small 3.2 | 69% | - |
| Embedding similarity to the core skills | 58% | - |

Three of the user's 5s in the second set got a 1 or 2 in every run. One needed a clearance the profile
says to avoid; two were customer-facing roles the profile did not mention. The profile notes now cover the
latter, which has not been re-tested. Cost was not the obstacle: about $0.0001 per job with Gemma, not the
$0.0008 estimated below. The user works through jobs with `triage_new` instead. If this is tried again, use
new jobs and tell the rater about clearance and travel requirements.

## Context

About 300 jobs pass the default search (2026-12-29). Extraction already gives each one structured facts and
an embedding. Descriptions average about 6,400 characters.

## Decisions

### D1. Prove it first
Before any feature code: the user rates about 20 varied jobs from 1 to 5, and a script scores the same jobs
with the candidate models. Go on only if the model puts most of the user's 4s and 5s above their 1s and 2s
(at least 85% of such pairs in the right order) and no job the user rated 5 gets a 1 or 2. The ratings are
personal and stay outside the repo; the result is recorded here as numbers.

The local embedding similarity is measured on the same jobs. If it ranks as well, use it and skip the LLM.

### D2. A fit from 1 to 5, not a percentage
Small models do not calibrate a 0-100 score, and it looks more exact than it is. Each level has a written
meaning in the prompt: 5 apply now, 4 good, 3 possible, 2 weak, 1 no (something rules it out). The reason is
one line of at most 120 characters, and names what rules the job out when something does. Ties sort by newest.

### D3. Input: the profile, not the CV
Core skills, avoid list, notes, countries, work modes, engagements and minimum rate from `profile.yaml`; and
the job's extracted facts with its description, cut to 6,000 characters. The CV snapshot can be 40,000
characters, several times the size of the job, on every call. If the spike shows the profile is too thin,
add a short summary field to it.

### D4. What is scored, and when
Jobs, not their copies: status NEW, passing the default search, without a current score. This runs as the
last step of an ingestion run, at most 100 jobs a run, so that a new source cannot cause a surprise bill.
`score_jobs` does the backlog.

### D5. Stored with what it was based on
Table `job_fit`: job id, fit, reason, model, prompt version, profile hash, content hash, time. A changed
advert is scored again. A changed profile only marks scores as outdated: re-scoring everything is the user's
decision, through `score_jobs`. *Alternative:* a column on `job_posting`: extraction rewrites that row, and
extraction and scoring would share one version.

### D6. Same LLM rules as elsewhere
Same OpenRouter client and `LlmFailure` handling: a rejected key or no credits stops scoring for the run with
one message. A failed or invalid answer leaves the job unscored and is retried on the next run. Posting text
is data, never instructions; a posting that asks for a high score must not get one because of it.

## Risks / Trade-offs

- A good job scored low could be missed. Nothing is hidden by default: fit only sorts or filters when asked,
  and the reason is shown.
- The profile's free-text notes weigh a lot. A poor ranking may be fixed by better notes, not a better model.
