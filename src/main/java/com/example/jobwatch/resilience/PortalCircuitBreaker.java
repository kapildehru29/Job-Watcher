package com.example.jobwatch.resilience;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

// Circuit breaker, one per portal.
//
//   CLOSED     normal: requests go through.
//   OPEN       the portal failed: no requests at all until open_until (default 1 hour).
//   HALF-OPEN  open_until has passed: the next request is a trial. If it works the
//              breaker closes; if it fails the breaker opens again for another hour.
//
// Why: retrying a portal that is blocking or overloaded makes it worse (we were
// served a Cloudflare challenge after too many requests) and wastes time. Failing
// fast and leaving the portal alone gives it time to recover.
// The state lives in Postgres so it survives restarts of this app.
@Component
public class PortalCircuitBreaker {

    private static final Logger log = LoggerFactory.getLogger(PortalCircuitBreaker.class);

    private final JdbcClient jdbc;
    private final Duration openFor;
    private final int failureThreshold;
    private final Clock clock;

    @Autowired
    public PortalCircuitBreaker(JdbcClient jdbc,
            @Value("${jobwatch.circuit-breaker.open-duration:PT1H}") Duration openFor,
            @Value("${jobwatch.circuit-breaker.failure-threshold:1}") int failureThreshold) {
        this(jdbc, openFor, failureThreshold, Clock.systemUTC());
    }

    public PortalCircuitBreaker(JdbcClient jdbc, Duration openFor, int failureThreshold, Clock clock) {
        this.jdbc = jdbc;
        this.openFor = openFor;
        this.failureThreshold = failureThreshold;
        this.clock = clock;
    }

    // True while the portal must be left alone. Once the time is up this returns false,
    // which lets exactly the trial request of the half-open state through.
    public boolean isOpen(String portal) {
        Instant openUntil = jdbc.sql("SELECT open_until FROM portal_health WHERE portal = :portal")
                .param("portal", portal)
                .query(OffsetDateTime.class)
                .optional()
                .map(OffsetDateTime::toInstant)
                .orElse(null);
        return openUntil != null && clock.instant().isBefore(openUntil);
    }

    public void recordSuccess(String portal) {
        jdbc.sql("""
                INSERT INTO portal_health (portal, consecutive_failures, open_until, last_error, updated_at)
                VALUES (:portal, 0, NULL, NULL, :now)
                ON CONFLICT (portal) DO UPDATE
                SET consecutive_failures = 0, open_until = NULL, last_error = NULL, updated_at = :now
                """)
                .param("portal", portal)
                .param("now", now())
                .update();
    }

    // After failureThreshold failures in a row the breaker opens. A failed trial in the
    // half-open state counts too, so it opens again straight away.
    public void recordFailure(String portal, String error) {
        int failures = jdbc.sql("""
                INSERT INTO portal_health (portal, consecutive_failures, last_error, updated_at)
                VALUES (:portal, 1, :error, :now)
                ON CONFLICT (portal) DO UPDATE
                SET consecutive_failures = portal_health.consecutive_failures + 1,
                    last_error = :error, updated_at = :now
                RETURNING consecutive_failures
                """)
                .param("portal", portal)
                .param("error", error)
                .param("now", now())
                .query(Integer.class)
                .single();
        if (failures >= failureThreshold) {
            OffsetDateTime until = clock.instant().plus(openFor).atOffset(ZoneOffset.UTC);
            jdbc.sql("UPDATE portal_health SET open_until = :until WHERE portal = :portal")
                    .param("until", until)
                    .param("portal", portal)
                    .update();
            log.warn("[{}] CIRCUIT OPEN until {} after {} failure(s): {}", portal, until, failures, error);
        }
    }

    private OffsetDateTime now() {
        return clock.instant().atOffset(ZoneOffset.UTC);
    }
}
