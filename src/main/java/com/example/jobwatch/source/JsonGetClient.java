package com.example.jobwatch.source;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// GET a URL and return the body. Retries 429, 5xx and network errors with growing waits;
// any other status fails at once. Same rules as the Workday client, for the simpler GET-only sites.
public class JsonGetClient {

    private static final Logger log = LoggerFactory.getLogger(JsonGetClient.class);
    private static final int MAX_ATTEMPTS = 3;
    private static final String USER_AGENT = "JobWatch/1.0 (personal job alert script)";

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final long baseBackoffMs;

    public JsonGetClient(long baseBackoffMs) {
        this.baseBackoffMs = baseBackoffMs;
    }

    public String get(String url) throws InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .GET()
                .build();
        for (int attempt = 1; ; attempt++) {
            String failure;
            IOException cause = null;
            try {
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                int status = response.statusCode();
                if (status == 200) {
                    return response.body();
                }
                failure = "HTTP " + status + " from " + url;
                if (status != 429 && status < 500) {
                    throw new SourceException(failure);
                }
            } catch (IOException e) {
                failure = "I/O error calling " + url + ": " + e;
                cause = e;
            }
            if (attempt == MAX_ATTEMPTS) {
                throw new SourceException("Gave up after " + MAX_ATTEMPTS + " attempts. " + failure, cause);
            }
            long backoff = baseBackoffMs * (1L << (attempt - 1)) + ThreadLocalRandom.current().nextLong(baseBackoffMs / 2 + 1);
            log.warn("{} (attempt {}), retrying in {} ms", failure, attempt, backoff);
            Thread.sleep(backoff);
        }
    }
}
