CREATE TABLE jobs (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    portal        TEXT        NOT NULL,
    external_id   TEXT        NOT NULL,
    title         TEXT        NOT NULL,
    location      TEXT,
    posted_on     TEXT,
    url           TEXT        NOT NULL,
    passed_filter BOOLEAN     NOT NULL,
    status        TEXT        NOT NULL CHECK (status IN ('NEW', 'BASELINE')),
    first_seen_at TIMESTAMPTZ NOT NULL,
    UNIQUE (portal, external_id)
);
