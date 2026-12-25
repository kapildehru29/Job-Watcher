package com.example.jobwatch.source;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.example.jobwatch.config.JobWatchProperties.Portal;
import com.example.jobwatch.model.JobPosting;
import com.sun.net.httpserver.HttpServer;

class GreenhouseSourceTest {

    private static final String BODY = """
            {"jobs": [
              {"id": 101, "title": "Backend Engineer", "absolute_url": "https://x/101",
               "first_published": "2026-12-20T10:00:00-05:00", "updated_at": "2026-12-24T10:00:00-05:00",
               "location": {"name": "Bengaluru, India"},
               "content": "&lt;p&gt;Build &amp;amp; run Java services&lt;/p&gt;&lt;ul&gt;&lt;li&gt;Spring Boot&lt;/li&gt;&lt;/ul&gt;"},
              {"id": 102, "title": "No Text Job", "absolute_url": "https://x/102",
               "updated_at": "2026-12-22T10:00:00Z", "location": {"name": "Remote"}, "content": ""},
              {"id": 103, "title": "", "absolute_url": "https://x/103"}
            ]}""";

    private final List<String> paths = new ArrayList<>();
    private int status = 200;
    private String body = BODY;
    private HttpServer server;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            paths.add(exchange.getRequestURI().toString());
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void readsJobsWithTextAndDateFromOneRequest() throws Exception {
        List<JobPosting> jobs = new GreenhouseSource().fetchAll(portal());

        assertThat(paths).containsExactly("/v1/boards/acme/jobs?content=true");
        assertThat(jobs).extracting(JobPosting::externalId).containsExactly("101", "102");
        JobPosting first = jobs.get(0);
        assertThat(first.location()).isEqualTo("Bengaluru, India");
        assertThat(first.postedDate()).isEqualTo(LocalDate.of(2026, 12, 20));
        assertThat(first.description()).contains("Build & run Java services").contains("- Spring Boot")
                .doesNotContain("<");
    }

    @Test
    void aJobWithoutTextFallsBackToUpdatedDateAndItsTitle() throws Exception {
        JobPosting second = new GreenhouseSource().fetchAll(portal()).get(1);

        assertThat(second.postedDate()).isEqualTo(LocalDate.of(2026, 12, 22));
        assertThat(second.description()).isEqualTo("No Text Job");
    }

    @Test
    void badStatusAndBadBodyAreErrors() {
        status = 404;
        assertThatThrownBy(() -> new GreenhouseSource().fetchAll(portal())).isInstanceOf(SourceException.class);

        status = 200;
        body = "<html>blocked</html>";
        assertThatThrownBy(() -> new GreenhouseSource().fetchAll(portal())).isInstanceOf(SourceException.class);
    }

    private Portal portal() {
        return new Portal("acme", "greenhouse", "http://127.0.0.1:" + server.getAddress().getPort(),
                null, null, "acme", List.of());
    }
}
