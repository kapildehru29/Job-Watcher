-- NULL means "not yet sent to Kafka". The poller retries these on its next run.
ALTER TABLE jobs ADD COLUMN published_at TIMESTAMPTZ;

CREATE TABLE job_scores (
    job_id      BIGINT      PRIMARY KEY REFERENCES jobs (id),
    score       INT         NOT NULL CHECK (score BETWEEN 0 AND 100),
    reason      TEXT        NOT NULL,
    scored_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    notified_at TIMESTAMPTZ
);
