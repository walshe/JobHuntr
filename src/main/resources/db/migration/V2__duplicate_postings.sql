-- duplicate-postings: a copy of a job points at it (design D1); match_key says which postings are the
-- same job (design D2). Existing rows are keyed and linked by DuplicateBackfill at startup (design D5),
-- since the key is computed in Java.
ALTER TABLE job_posting
    ADD COLUMN match_key    text,
    ADD COLUMN duplicate_of text REFERENCES job_posting (id) ON DELETE SET NULL,
    ADD CONSTRAINT job_posting_not_own_copy_ck CHECK (duplicate_of <> id);

CREATE INDEX job_posting_match_key_idx    ON job_posting (match_key) WHERE duplicate_of IS NULL;
CREATE INDEX job_posting_duplicate_of_idx ON job_posting (duplicate_of);
