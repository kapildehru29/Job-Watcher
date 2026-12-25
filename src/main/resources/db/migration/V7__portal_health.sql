-- Circuit breaker state, one row per portal. Kept in the database, not in memory,
-- so a restart of the app does not forget that a portal has just refused us.
CREATE TABLE portal_health (
    portal               TEXT        PRIMARY KEY,
    consecutive_failures INT         NOT NULL DEFAULT 0,
    open_until           TIMESTAMPTZ,
    last_error           TEXT,
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT now()
);
