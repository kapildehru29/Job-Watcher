CREATE TABLE IF NOT EXISTS jobs (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    portal TEXT NOT NULL,
    external_id TEXT NOT NULL,
    title TEXT NOT NULL,
    location TEXT,
    posted_on TEXT,
    url TEXT NOT NULL,
    passed_filter INTEGER NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('NEW', 'BASELINE')),
    first_seen_at TEXT NOT NULL,
    UNIQUE (portal, external_id)
);