package com.example.jobwatch.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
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
import com.example.jobwatch.model.JobDetails;
import com.example.jobwatch.model.JobPosting;
import com.example.jobwatch.persistence.JobRepository;
import com.example.jobwatch.resilience.PortalCircuitBreaker;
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
        when(client.type()).thenReturn("workday");
        jdbc.sql("DELETE FROM jobs").update();
        jdbc.sql("DELETE FROM portal_health").update();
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

        // The failure opened the circuit breaker; pretend the hour has passed.
        jdbc.sql("DELETE FROM portal_health").update();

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

    @Test
    void firstRunScoresFreshCandidatesAndFetchesTheirDescription() throws Exception {
        PollService service = bengaluruService();
        JobPosting fresh = posted("2", "Bengaluru", "Posted Today");
        JobPosting stale = posted("3", "Bengaluru", "Posted 30+ Days Ago");
        when(client.fetchAll(acme)).thenReturn(List.of(fresh, stale));
        when(client.fetchDetails(any(), any())).thenReturn(
                new JobDetails("Needs Java", java.time.LocalDate.of(2026, 12, 23)));

        service.poll();

        // Even on the first run the fresh job is a candidate; the old one is only recorded.
        assertThat(statuses()).containsExactly("2:NEW", "3:BASELINE");
        verify(client, times(1)).fetchDetails(any(), any());
        assertThat(jdbc.sql("SELECT description || '|' || posted_date FROM jobs WHERE external_id = '2'")
                .query(String.class).single()).isEqualTo("Needs Java|2026-12-23");
    }

    @Test
    void jobsOutsideBengaluruAreNotCandidates() throws Exception {
        PollService service = bengaluruService();
        when(client.fetchAll(acme)).thenReturn(List.of(posted("4", "Pune", "Posted Today")));

        service.poll();

        assertThat(jdbc.sql("SELECT passed_filter FROM jobs WHERE external_id = '4'")
                .query(Boolean.class).single()).isFalse();
    }

    @Test
    void multiLocationJobIsDroppedWhenNoOfficeIsInBengaluru() throws Exception {
        PollService service = bengaluruService();
        when(client.fetchAll(acme)).thenReturn(List.of(
                posted("5", "2 Locations", "Posted Today"), posted("6", "3 Locations", "Posted Today")));
        when(client.fetchDetails(any(), any()))
                .thenReturn(new JobDetails("text", null, List.of("Pune, India", "Delhi, India")))
                .thenReturn(new JobDetails("text", null, List.of("Pune, India", "Bengaluru, India")));

        service.poll();

        assertThat(jdbc.sql("SELECT external_id || ':' || passed_filter FROM jobs ORDER BY external_id")
                .query(String.class).list()).containsExactly("5:false", "6:true");
    }

    @Test
    void failedDescriptionFetchLeavesTheJobWaitingAndStopsHammeringThePortal() throws Exception {
        PollService service = bengaluruService();
        when(client.fetchAll(acme)).thenReturn(List.of(
                posted("7", "Bengaluru", "Posted Today"), posted("8", "Bengaluru", "Posted Today")));
        when(client.fetchDetails(any(), any())).thenReturn(new JobDetails(null, null));

        service.poll();

        // One failure, so the second job is not even tried this time. Both stay candidates.
        verify(client, times(1)).fetchDetails(any(), any());
        assertThat(jdbc.sql("SELECT count(*) FROM jobs WHERE passed_filter AND description IS NULL")
                .query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void jobsThatArriveWithTheirTextAreStoredWithoutADetailRequest() throws Exception {
        PollService service = bengaluruService();
        var withText = new JobPosting("10", "Engineer", "Bengaluru", "", "http://x/10", "",
                "Needs Java", java.time.LocalDate.now());
        var elsewhere = new JobPosting("11", "Engineer", "Pune", "", "http://x/11", "",
                "Needs Go", java.time.LocalDate.now());
        when(client.fetchAll(acme)).thenReturn(List.of(withText, elsewhere));

        service.poll();

        verify(client, never()).fetchDetails(any(), any());
        assertThat(jdbc.sql("SELECT external_id || ':' || coalesce(description, '-') || ':' || posted_date FROM jobs ORDER BY external_id")
                .query(String.class).list())
                .containsExactly("10:Needs Java:" + java.time.LocalDate.now(), "11:-:" + java.time.LocalDate.now());
    }

    @Test
    void portalWithAnUnknownTypeFailsAloneAndOpensItsBreaker() throws Exception {
        var odd = new Portal("odd", "taleo", null, null, null, null, List.of());
        PollService service = service(odd, acme);
        when(client.fetchAll(acme)).thenReturn(List.of(job("1", "Engineer")));

        service.poll();

        assertThat(statuses()).containsExactly("1:BASELINE");
        assertThat(breaker().isOpen("odd")).isTrue();
    }

    @Test
    void portalWithAnOpenBreakerIsNotContactedAtAll() throws Exception {
        breaker().recordFailure("acme", "blocked");

        service(acme).poll();

        verify(client, never()).fetchAll(any());
    }

    @Test
    void aFailingPortalOpensItsBreakerSoTheNextPollLeavesItAlone() throws Exception {
        PollService service = service(acme);
        when(client.fetchAll(acme)).thenThrow(new WorkdayException("HTTP 429"));

        service.poll();
        service.poll();

        verify(client, times(1)).fetchAll(acme);
        assertThat(breaker().isOpen("acme")).isTrue();
    }

    private PortalCircuitBreaker breaker() {
        return new PortalCircuitBreaker(jdbc, Duration.ofHours(1), 1, java.time.Clock.systemUTC());
    }

    private PollService bengaluruService() {
        var properties = new JobWatchProperties(Duration.ofHours(1), 0, 1,
                new Filter(List.of("Bengaluru"), List.of(), 3), List.of(acme));
        return new PollService(properties, List.of(client), new JobFilter(properties), repository,
                publisher, new TransactionTemplate(transactionManager), breaker());
    }

    private static JobPosting posted(String id, String location, String postedOn) {
        return new JobPosting(id, "Engineer", location, postedOn, "http://x/" + id, "/job/" + id);
    }

    private PollService service(Portal... portals) {
        var properties = new JobWatchProperties(Duration.ofHours(1), 0, 1,
                new Filter(List.of(), List.of(), 0), List.of(portals));
        return new PollService(properties, List.of(client), new JobFilter(properties), repository,
                publisher, new TransactionTemplate(transactionManager), breaker());
    }

    private List<String> statuses() {
        return jdbc.sql("SELECT external_id || ':' || status FROM jobs ORDER BY external_id")
                .query(String.class)
                .list();
    }

    private static Portal portal(String name) {
        return new Portal(name, null, "http://unused", "t", "s", null, List.of(""));
    }

    private static JobPosting job(String id, String title) {
        return new JobPosting(id, title, "Pune", "today", "http://x/" + id);
    }
}
