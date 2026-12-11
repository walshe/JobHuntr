-- JobHuntr schema v1 (design D6). Enums are text + CHECK so new values only need a migration
-- that swaps the constraint.

CREATE EXTENSION IF NOT EXISTS vector;

-- Bronze: every fetched document, stored unchanged (D2).
CREATE TABLE raw_document (
    id                bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    source            text        NOT NULL,
    source_ref        text        NOT NULL,
    url               text,
    fetched_at        timestamptz NOT NULL,
    last_seen_at      timestamptz NOT NULL,
    content_type      text        NOT NULL,
    body              text        NOT NULL,
    content_hash      text        NOT NULL,
    extraction_state  text        NOT NULL DEFAULT 'PENDING'
        CHECK (extraction_state IN ('PENDING', 'DONE', 'SKIPPED', 'FAILED')),
    extractor_version text,
    error             text,
    CONSTRAINT raw_document_source_ref_uk UNIQUE (source, source_ref)
);
CREATE INDEX raw_document_pending_idx ON raw_document (id) WHERE extraction_state = 'PENDING';

-- Silver: one normalised posting per extracted raw document.
CREATE TABLE job_posting (
    id                  text PRIMARY KEY CHECK (id ~ '^jp_[a-z0-9]{6}$'),
    raw_document_id     bigint      NOT NULL UNIQUE REFERENCES raw_document (id),
    source              text        NOT NULL,
    source_ref          text        NOT NULL,
    url                 text,
    title               text        NOT NULL,
    company             text,
    engagement          text        NOT NULL
        CHECK (engagement IN ('CONTRACT', 'FREELANCE', 'FIXED_TERM', 'PERMANENT', 'UNKNOWN')),
    work_mode           text        NOT NULL
        CHECK (work_mode IN ('REMOTE', 'HYBRID', 'ONSITE', 'UNKNOWN')),
    rate_text           text,
    rate_min            numeric(12, 2),
    rate_max            numeric(12, 2),
    currency            char(3),
    rate_period         text CHECK (rate_period IN ('HOUR', 'DAY', 'WEEK', 'MONTH', 'YEAR')),
    usd_day_est         numeric(10, 2),
    rate_confidence     text        NOT NULL
        CHECK (rate_confidence IN ('STATED', 'INFERRED', 'NONE')),
    remote_scope        text        NOT NULL
        CHECK (remote_scope IN ('WORLDWIDE', 'REGION_RESTRICTED', 'TIMEZONE_RESTRICTED', 'UNCLEAR')),
    allowed_regions     text[]      NOT NULL DEFAULT '{}',
    tz_overlap          text,
    skills              text[]      NOT NULL DEFAULT '{}',
    summary             text CHECK (char_length(summary) <= 200),
    description         text,
    posted_at           timestamptz,
    first_seen_at       timestamptz NOT NULL,
    last_seen_at        timestamptz NOT NULL,
    status              text        NOT NULL DEFAULT 'NEW'
        CHECK (status IN ('NEW', 'SHORTLISTED', 'APPLIED', 'IN_PROCESS', 'OFFER', 'REJECTED', 'DISMISSED')),
    attributes          jsonb       NOT NULL DEFAULT '{}',
    extraction_warnings text[]      NOT NULL DEFAULT '{}',
    extractor_version   text        NOT NULL,
    embedding           vector(384),
    CONSTRAINT job_posting_source_ref_uk UNIQUE (source, source_ref),
    CONSTRAINT job_posting_rate_range_ck CHECK (rate_min IS NULL OR rate_max IS NULL OR rate_min <= rate_max)
);
CREATE INDEX job_posting_status_idx        ON job_posting (status);
CREATE INDEX job_posting_work_mode_idx     ON job_posting (work_mode);
CREATE INDEX job_posting_first_seen_idx    ON job_posting (first_seen_at DESC, id DESC);
CREATE INDEX job_posting_usd_day_idx       ON job_posting (usd_day_est DESC NULLS LAST);
CREATE INDEX job_posting_skills_gin        ON job_posting USING gin (skills);
CREATE INDEX job_posting_regions_gin       ON job_posting USING gin (allowed_regions);
CREATE INDEX job_posting_embedding_hnsw    ON job_posting USING hnsw (embedding vector_cosine_ops);

-- Status history; an event only when the status actually changes.
CREATE TABLE job_status_event (
    id      bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    job_id  text        NOT NULL REFERENCES job_posting (id) ON DELETE CASCADE,
    status  text        NOT NULL
        CHECK (status IN ('NEW', 'SHORTLISTED', 'APPLIED', 'IN_PROCESS', 'OFFER', 'REJECTED', 'DISMISSED')),
    note    text,
    at      timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX job_status_event_job_idx ON job_status_event (job_id, at);

-- Ingestion runs. Ids look like run_1, run_2 ... (D6) but are derived from a numeric seq, which is
-- what ordering must use: as text, 'run_10' sorts before 'run_9'.
CREATE TABLE ingestion_run (
    seq         bigint GENERATED ALWAYS AS IDENTITY UNIQUE,
    id          text GENERATED ALWAYS AS ('run_' || seq) STORED PRIMARY KEY,
    trigger     text        NOT NULL CHECK (trigger IN ('SCHEDULED', 'MANUAL')),
    status      text        NOT NULL DEFAULT 'RUNNING' CHECK (status IN ('RUNNING', 'DONE', 'FAILED')),
    started_at  timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz
);

CREATE TABLE ingestion_run_source (
    run_id    text NOT NULL REFERENCES ingestion_run (id) ON DELETE CASCADE,
    source    text NOT NULL,
    fetched   int  NOT NULL DEFAULT 0,
    unchanged int  NOT NULL DEFAULT 0,
    extracted int  NOT NULL DEFAULT 0,
    new_jobs  int  NOT NULL DEFAULT 0,
    failed    int  NOT NULL DEFAULT 0,
    error     text,
    PRIMARY KEY (run_id, source)
);
