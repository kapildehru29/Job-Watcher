package com.example.jobwatch.workday;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.example.jobwatch.config.JobWatchProperties;
import com.example.jobwatch.config.JobWatchProperties.Portal;
import com.example.jobwatch.model.JobDetails;
import com.example.jobwatch.model.JobPosting;
import com.sun.net.httpserver.HttpServer;

// Runs the real client against a tiny HTTP server inside the test (built into the JDK).
class WorkdayClientTest {

    private record Reply(int status, String body) {
    }

    private final List<String> requests = new ArrayList<>();
    private Function<String, Reply> responder;
    private HttpServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(request);
            Reply reply = responder.apply(request);
            byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(reply.status(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void readsAllPagesAndBuildsPublicUrls() throws Exception {
        responder = request -> request.contains("\"offset\":0")
                ? page(21, "A")
                : page(0, "B"); // Workday reports the total on the first page only

        List<JobPosting> jobs = client(5).fetchAll(portal(""));

        assertThat(jobs).extracting(JobPosting::externalId).containsExactly("A", "B");
        assertThat(jobs.get(0).url()).endsWith("/en-US/site/job/A");
        assertThat(requests).hasSize(2);
    }

    @Test
    void stopsAtThePageCap() throws Exception {
        responder = request -> page(1000, "A");

        client(2).fetchAll(portal(""));

        assertThat(requests).hasSize(2);
    }

    @Test
    void jobMatchingTwoSearchesIsReturnedOnce() throws Exception {
        responder = request -> page(1, "A");

        assertThat(client(5).fetchAll(portal("java", "backend"))).hasSize(1);
        assertThat(requests).hasSize(2);
    }

    @Test
    void retriesAfterTooManyRequests() throws Exception {
        responder = request -> requests.size() == 1 ? new Reply(429, "") : page(1, "A");

        assertThat(client(5).fetchAll(portal(""))).hasSize(1);
        assertThat(requests).hasSize(2);
    }

    @Test
    void doesNotRetryOtherClientErrors() {
        responder = request -> new Reply(404, "");

        assertThatThrownBy(() -> client(5).fetchAll(portal("")))
                .isInstanceOf(WorkdayException.class)
                .hasMessageContaining("404");
        assertThat(requests).hasSize(1);
    }

    // Takes about 8 seconds, because it sits through the real backoff (1s, 2s, 4s).
    @Test
    void givesUpAfterFourAttempts() {
        responder = request -> new Reply(503, "");

        assertThatThrownBy(() -> client(5).fetchAll(portal("")))
                .hasMessageContaining("Gave up after 4 attempts");
        assertThat(requests).hasSize(4);
    }

    @Test
    void rejectsAResponseThatIsNotAJobList() {
        responder = request -> new Reply(200, "<html>Security Check</html>");

        assertThatThrownBy(() -> client(5).fetchAll(portal("")))
                .isInstanceOf(WorkdayException.class);
    }

    @Test
    void readsDescriptionAndPostingDateFromTheDetailApi() throws Exception {
        responder = request -> new Reply(200, """
                {"jobPostingInfo": {"startDate": "2026-12-23", "location": "Pune, India",
                 "additionalLocations": ["Bengaluru, India"],
                 "jobDescription": "<p>Build <b>Java</b> services &amp; APIs</p><ul><li>Spring Boot</li></ul>"}}
                """);

        JobDetails details = client(5).fetchDetails(portal(""), jobWithPath("/job/1"));

        assertThat(details.description()).contains("Build Java services & APIs").contains("- Spring Boot");
        assertThat(details.postedDate()).isEqualTo(java.time.LocalDate.of(2026, 12, 23));
        assertThat(details.locations()).containsExactly("Pune, India", "Bengaluru, India");
    }

    @Test
    void aFailedDetailRequestGivesEmptyDetailsInsteadOfAnError() throws Exception {
        responder = request -> new Reply(404, "");
        assertThat(client(5).fetchDetails(portal(""), jobWithPath("/job/1")).description()).isNull();

        responder = request -> new Reply(200, "<html>Security Check</html>");
        assertThat(client(5).fetchDetails(portal(""), jobWithPath("/job/1")).description()).isNull();
    }

    @Test
    void longDescriptionsAreCut() {
        assertThat(WorkdayClient.htmlToText("<p>" + "word ".repeat(5000) + "</p>")).hasSize(5000);
    }

    private static JobPosting jobWithPath(String path) {
        return new JobPosting("1", "Engineer", "Pune", "today", "http://x" + path, path);
    }

    private static Reply page(int total, String id) {
        return new Reply(200, """
                {"total": %d, "jobPostings": [{"title": "Engineer", "externalPath": "/job/%s",
                 "locationsText": "Pune", "postedOn": "today", "bulletFields": ["%s"]}]}
                """.formatted(total, id, id));
    }

    private static WorkdayClient client(int maxPages) {
        return new WorkdayClient(new JobWatchProperties(Duration.ofHours(1), 0, maxPages, null, List.of()));
    }

    private Portal portal(String... searchTexts) {
        String host = "http://127.0.0.1:" + server.getAddress().getPort();
        return new Portal("test", null, host, "tenant", "site", null, List.of(searchTexts));
    }
}
