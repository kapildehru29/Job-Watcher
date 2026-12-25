package com.example.jobwatch.resilience;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
class PortalCircuitBreakerTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    // A clock the test can move forward, so we do not wait a real hour.
    static class MovableClock extends Clock {
        Instant now = Instant.parse("2026-12-24T10:00:00Z");

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @Autowired
    JdbcClient jdbc;

    MovableClock clock = new MovableClock();
    PortalCircuitBreaker breaker;

    @BeforeEach
    void fresh() {
        jdbc.sql("DELETE FROM portal_health").update();
        breaker = new PortalCircuitBreaker(jdbc, Duration.ofHours(1), 1, clock);
    }

    @Test
    void startsClosed() {
        assertThat(breaker.isOpen("acme")).isFalse();
    }

    @Test
    void opensOnFailureStaysOpenForAnHourThenAllowsATrial() {
        breaker.recordFailure("acme", "HTTP 429");

        assertThat(breaker.isOpen("acme")).isTrue();
        clock.now = clock.now.plus(Duration.ofMinutes(59));
        assertThat(breaker.isOpen("acme")).isTrue();

        // Half-open: the hour is up, so one trial request is allowed through.
        clock.now = clock.now.plus(Duration.ofMinutes(2));
        assertThat(breaker.isOpen("acme")).isFalse();
    }

    @Test
    void aFailedTrialOpensTheBreakerAgainForAnotherHour() {
        breaker.recordFailure("acme", "first");
        clock.now = clock.now.plus(Duration.ofMinutes(61));
        assertThat(breaker.isOpen("acme")).isFalse();

        breaker.recordFailure("acme", "trial failed");

        assertThat(breaker.isOpen("acme")).isTrue();
    }

    @Test
    void aSuccessfulTrialClosesItAndForgetsTheFailures() {
        breaker.recordFailure("acme", "x");
        clock.now = clock.now.plus(Duration.ofMinutes(61));

        breaker.recordSuccess("acme");

        assertThat(breaker.isOpen("acme")).isFalse();
        assertThat(jdbc.sql("SELECT consecutive_failures FROM portal_health WHERE portal = 'acme'")
                .query(Integer.class).single()).isZero();
    }

    @Test
    void portalsAreIndependent() {
        breaker.recordFailure("acme", "x");

        assertThat(breaker.isOpen("acme")).isTrue();
        assertThat(breaker.isOpen("other")).isFalse();
    }

    @Test
    void thresholdOfThreeNeedsThreeFailuresInARow() {
        var tolerant = new PortalCircuitBreaker(jdbc, Duration.ofHours(1), 3, clock);

        tolerant.recordFailure("acme", "1");
        tolerant.recordFailure("acme", "2");
        assertThat(tolerant.isOpen("acme")).isFalse();

        tolerant.recordFailure("acme", "3");
        assertThat(tolerant.isOpen("acme")).isTrue();
    }
}
