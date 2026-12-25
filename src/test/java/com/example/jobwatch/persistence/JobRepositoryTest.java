package com.example.jobwatch.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.JdbcTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.example.jobwatch.model.JobPosting;

// Runs against a real throw-away Postgres container; Flyway applies V1__init.sql.
@JdbcTest
@Import(JobRepository.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
class JobRepositoryTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    JobRepository repository;

    private static JobPosting job(String id) {
        return new JobPosting(id, "Backend Engineer", "Bengaluru", "Posted today", "http://x/" + id);
    }

    @Test
    void insertsNewJobAndIgnoresDuplicate() {
        assertThat(repository.insertIfNew("acme", job("1"), true, "NEW")).isTrue();
        assertThat(repository.insertIfNew("acme", job("1"), true, "NEW")).isFalse();
        assertThat(repository.countForPortal("acme")).isEqualTo(1);
    }

    @Test
    void sameExternalIdOnDifferentPortalIsNotDuplicate() {
        assertThat(repository.insertIfNew("p1", job("7"), true, "BASELINE")).isTrue();
        assertThat(repository.insertIfNew("p2", job("7"), false, "BASELINE")).isTrue();
    }

    @Autowired
    org.springframework.jdbc.core.simple.JdbcClient jdbc;

    @Test
    void jobWaitsForItsDescriptionButIsNotHeldBackForever() {
        repository.insertIfNew("wait", job("1"), true, "NEW");
        assertThat(repository.findUnpublished()).extracting("portal").doesNotContain("wait");
        assertThat(repository.findMissingDescription()).extracting("portal").contains("wait");

        repository.saveDetails(idOf("wait"), "Needs Java", null);
        assertThat(repository.findUnpublished()).extracting("portal").contains("wait");

        // A job with no description after a day is scored on its title alone.
        repository.insertIfNew("old", job("2"), true, "NEW");
        jdbc.sql("UPDATE jobs SET first_seen_at = now() - interval '2 days' WHERE portal = 'old'").update();
        assertThat(repository.findUnpublished()).extracting("portal").contains("old");
    }

    private long idOf(String portal) {
        return jdbc.sql("SELECT id FROM jobs WHERE portal = :p").param("p", portal).query(Long.class).single();
    }
}
