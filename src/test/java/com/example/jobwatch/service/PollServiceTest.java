package com.example.jobwatch.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.jdbc.JdbcTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.example.jobwatch.config.JobWatchProperties;
import com.example.jobwatch.config.JobWatchProperties.Filter;
import com.example.jobwatch.config.JobWatchProperties.Portal;
import com.example.jobwatch.filter.JobFilter;
import com.example.jobwatch.model.JobPosting;
import com.example.jobwatch.persistence.JobRepository;
import com.example.jobwatch.workday.WorkdayClient;
import com.example.jobwatch.workday.WorkdayException;

@JdbcTest
@Import(JobRepository.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
// @JdbcTest normally wraps each test in a transaction and rolls it back. That would
// hide what PollService's own transaction does, so it is switched off here.
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PollServiceTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    JobRepository repository;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    PlatformTransactionManager transactionManager;

    @MockitoBean
    WorkdayClient client;
    @MockitoBean
    DiscoveryPublisher publisher;

    private final Portal acme = portal("acme");
    private final Portal other = portal("other");

    @BeforeEach
    void emptyTable() {
        jdbc.sql("DELETE FROM jobs").update();
    }

    @Test
    void firstRunIsBaselineAndLaterJobsAreNew() throws Exception {
        PollService service = service(acme);
        when(client.fetchAll(acme))
                .thenReturn(List.of(job("1", "Engineer")))
                .thenReturn(List.of(job("1", "Engineer"), job("2", "Engineer")));

        service.poll();
        service.poll();

        assertThat(statuses()).containsExactly("1:BASELINE", "2:NEW");
    }

    @Test
    void baselineThatFailsHalfwaySavesNothing() throws Exception {
        PollService service = service(acme);
        // The second job breaks the NOT NULL rule on title, after the first was inserted.
        when(client.fetchAll(acme))
                .thenReturn(List.of(job("1", "Engineer"), job("2", null)))
                .thenReturn(List.of(job("1", "Engineer"), job("2", "Engineer")));

        service.poll();
        assertThat(statuses()).isEmpty();

        // So the next run is still a baseline, and nothing is reported as new.
        service.poll();
        assertThat(statuses()).containsExactly("1:BASELINE", "2:BASELINE");
    }

    @Test
    void oneFailingPortalDoesNotStopTheOthers() throws Exception {
        PollService service = service(acme, other);
        when(client.fetchAll(acme)).thenThrow(new WorkdayException("boom"));
        when(client.fetchAll(other)).thenReturn(List.of(job("9", "Engineer")));

        service.poll();

        assertThat(statuses()).containsExactly("9:BASELINE");
    }

    private PollService service(Portal... portals) {
        var properties = new JobWatchProperties(Duration.ofHours(1), 0, 1,
                new Filter(List.of(), List.of()), List.of(portals));
        return new PollService(properties, client, new JobFilter(properties), repository,
                publisher, new TransactionTemplate(transactionManager));
    }

    private List<String> statuses() {
        return jdbc.sql("SELECT external_id || ':' || status FROM jobs ORDER BY external_id")
                .query(String.class)
                .list();
    }

    private static Portal portal(String name) {
        return new Portal(name, "http://unused", "t", "s", List.of(""));
    }

    private static JobPosting job(String id, String title) {
        return new JobPosting(id, title, "Pune", "today", "http://x/" + id);
    }
}
