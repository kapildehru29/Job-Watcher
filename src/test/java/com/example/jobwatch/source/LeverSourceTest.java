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

class LeverSourceTest {

    // 1766534400000 ms = 2025-12-24T00:00:00Z
    private static final String BODY = """
            [{"id": "a1", "text": "Backend Engineer", "hostedUrl": "https://jobs.lever.co/acme/a1",
              "createdAt": 1766534400000,
              "categories": {"location": "Bengaluru", "allLocations": ["Bengaluru", "London"]},
              "descriptionPlain": "Build Java services.",
              "lists": [{"text": "Requirements", "content": "<li>Spring Boot</li><li>Kafka</li>"}],
              "additionalPlain": "We are an equal opportunity employer."},
             {"id": "a2", "text": "Bare Job", "hostedUrl": "https://jobs.lever.co/acme/a2",
              "categories": {}, "descriptionPlain": ""},
             {"id": "a3", "hostedUrl": "https://jobs.lever.co/acme/a3"}]""";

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
    void readsJobsWithTextLocationsAndDate() throws Exception {
        List<JobPosting> jobs = new LeverSource().fetchAll(portal());

        assertThat(paths).containsExactly("/v0/postings/acme?mode=json");
        assertThat(jobs).extracting(JobPosting::externalId).containsExactly("a1", "a2");
        JobPosting first = jobs.get(0);
        assertThat(first.location()).isEqualTo("Bengaluru; London");
        assertThat(first.postedDate()).isEqualTo(LocalDate.of(2025, 12, 24));
        assertThat(first.description()).contains("Build Java services.").contains("Requirements")
                .contains("- Spring Boot").contains("equal opportunity");
    }

    @Test
    void aJobWithoutTextOrDateStillHasADescription() throws Exception {
        JobPosting bare = new LeverSource().fetchAll(portal()).get(1);

        assertThat(bare.description()).isEqualTo("Bare Job");
        assertThat(bare.postedDate()).isNull();
    }

    @Test
    void badStatusAndBadBodyAreErrors() {
        status = 404;
        assertThatThrownBy(() -> new LeverSource().fetchAll(portal())).isInstanceOf(SourceException.class);

        status = 200;
        body = "{\"error\": \"nope\"}";
        assertThatThrownBy(() -> new LeverSource().fetchAll(portal())).isInstanceOf(SourceException.class);
    }

    private Portal portal() {
        return new Portal("acme", "lever", "http://127.0.0.1:" + server.getAddress().getPort(),
                null, null, "acme", List.of());
    }
}
