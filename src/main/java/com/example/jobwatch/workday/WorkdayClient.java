package com.example.jobwatch.workday;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

import com.example.jobwatch.config.JobWatchProperties;
import com.example.jobwatch.config.JobWatchProperties.Portal;
import com.example.jobwatch.model.JobDetails;
import com.example.jobwatch.model.JobPosting;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@Component
public class WorkdayClient {
    private static final Logger log = LoggerFactory.getLogger(WorkdayClient.class);
    private static final int PAGE_SIZE = 20;
    private static final int MAX_ATTEMPTS = 4;
    private static final long BASE_BACKOFFS_MS = 1000;
    // HTTP 429 means "slow down", so wait much longer than for a server error: 5s, 10s, 20s.
    private static final long RATE_LIMIT_BACKOFF_MS = 5000;
    private static final String USER_AGENT = "JobWatch/1.0 (personal job alert script)";

    private final JobWatchProperties properties;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public WorkdayClient(JobWatchProperties properties) {
        this.properties = properties;
    }

    // --- Pagination ---

    public List<JobPosting> fetchAll(Portal portal) throws InterruptedException {
        // Keyed by externalId, so a job matching several searches is kept once.
        Map<String, JobPosting> jobs = new LinkedHashMap<>();

        for (int i = 0; i < portal.searchTexts().size(); i++) {
            if (i > 0) {
                politeDelay();
            }
            fetchSearch(portal, portal.searchTexts().get(i), jobs);
        }
        return new ArrayList<>(jobs.values());
    }

    private void fetchSearch(Portal portal, String searchText, Map<String, JobPosting> jobs)
            throws InterruptedException {
        int total = 0;

        for (int page = 0; page < properties.maxPagesPerPortal(); page++) {
            int offset = page * PAGE_SIZE;
            JsonNode root = fetchPage(portal, searchText, offset);

            if (page == 0) {
                total = root.path("total").asInt();
            }

            JsonNode postings = root.path("jobPostings");
            for (JsonNode node : postings) {
                String externalPath = node.path("externalPath").asText();
                if (!externalPath.isBlank()) {
                    JobPosting job = toJob(portal, node, externalPath);
                    jobs.putIfAbsent(job.externalId(), job);
                }
            }

            if (postings.isEmpty() || offset + PAGE_SIZE >= total) {
                log.info("[{}] search '{}' matched {} jobs", portal.name(), searchText, total);
                return;
            }
            politeDelay();
        }

        log.warn("[{}] search '{}' hit the page cap, {} jobs in total", portal.name(), searchText, total);
    }

    private void politeDelay() throws InterruptedException {
        long base = properties.requestDelayMs();
        Thread.sleep(base + ThreadLocalRandom.current().nextLong(base / 2 + 1));
    }

    // ---- Parsing ----

    private JsonNode fetchPage(Portal portal, String searchText, int offset) throws InterruptedException {
        String responseBody = send(buildRequest(portal, searchText, offset));
        try {
            JsonNode root = mapper.readTree(responseBody);
            if (!root.path("jobPostings").isArray()) {
                throw new WorkdayException("Response has no jobPostings array");
            }
            return root;
        } catch (JsonProcessingException e) {
            throw new WorkdayException("Response is not valid JSON", e);
        }
    }

    private JobPosting toJob(Portal portal, JsonNode node, String externalPath) {
        String externalId = node.path("bulletFields").path(0).asText();
        if (externalId.isBlank()) {
            externalId = externalPath;
        }
        return new JobPosting(
                externalId,
                node.path("title").asText(),
                node.path("locationsText").asText(),
                node.path("postedOn").asText(),
                portal.publicJobUrl(externalPath),
                externalPath);
    }

    // ---- Job detail ----

    private static final int MAX_DESCRIPTION_CHARS = 5000;

    // One extra request per job. Returns empty details (never throws for a bad
    // response) so a missing description cannot stop the job from being scored on its title.
    public JobDetails fetchDetails(Portal portal, JobPosting job) throws InterruptedException {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(portal.detailApiUrl(job.externalPath())))
                    .timeout(Duration.ofSeconds(20))
                    .header("Accept", "application/json")
                    .header("User-Agent", USER_AGENT)
                    .GET()
                    .build();
            JsonNode info = mapper.readTree(send(request)).path("jobPostingInfo");
            List<String> locations = new ArrayList<>();
            if (!info.path("location").asText("").isBlank()) {
                locations.add(info.path("location").asText());
            }
            info.path("additionalLocations").forEach(node -> locations.add(node.asText()));
            return new JobDetails(
                    htmlToText(info.path("jobDescription").asText("")),
                    parseDate(info.path("startDate").asText("")),
                    locations);
        } catch (WorkdayException | JsonProcessingException e) {
            log.warn("[{}] no description for '{}': {}", portal.name(), job.title(), e.getMessage());
            return new JobDetails(null, null, List.of());
        }
    }

    static String htmlToText(String html) {
        String text = html
                .replaceAll("(?i)<\\s*(br|/p|/li|/h[1-6]|/div)\\s*/?>", "\n")
                .replaceAll("(?i)<\\s*li[^>]*>", "- ")
                .replaceAll("<[^>]+>", " ");
        text = HtmlUtils.htmlUnescape(text)
                .replace('\u00a0', ' ')
                .replaceAll("[ \\t]+", " ")
                .replaceAll("\\s*\\n\\s*", "\n")
                .strip();
        if (text.isEmpty()) {
            return null;
        }
        return text.length() > MAX_DESCRIPTION_CHARS ? text.substring(0, MAX_DESCRIPTION_CHARS) : text;
    }

    private static LocalDate parseDate(String value) {
        try {
            return value.isBlank() ? null : LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    // Detail requests are rate-limited harder than list requests (eBay allowed about four
    // in a row at the normal pace), so they are spaced at twice the usual delay.
    public void pauseBetweenDetails() throws InterruptedException {
        politeDelay();
        politeDelay();
    }

    // ---- HTTP request ----

    private HttpRequest buildRequest(Portal portal, String searchText, int offset) {
        Map<String, Object> body = Map.of(
                "appliedFacets", Map.of(),
                "limit", PAGE_SIZE,
                "offset", offset,
                "searchText", searchText);
        try {
            return HttpRequest.newBuilder(URI.create(portal.apiUrl()))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("User-Agent", USER_AGENT)
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                    .build();
        } catch (JsonProcessingException e) {
            throw new WorkdayException("Could not build request body", e);
        }
    }

    // ---- Retry loop ----

    private String send(HttpRequest request) throws InterruptedException {
        for (int attempt = 1; ; attempt++) {
            String failure;
            IOException cause = null;
            boolean rateLimited = false;
            try {
                HttpResponse<String> response =
                        http.send(request, HttpResponse.BodyHandlers.ofString());
                int status = response.statusCode();
                if (status == 200) {
                    return response.body();
                }
                failure = "HTTP " + status + " from " + request.uri();
                rateLimited = status == 429;
                if (status != 429 && status < 500) {
                    throw new WorkdayException(failure);
                }
            } catch (IOException e) {
                failure = "I/O error calling " + request.uri() + ": " + e;
                cause = e;
            }

            if (attempt == MAX_ATTEMPTS) {
                throw new WorkdayException("Gave up after " + MAX_ATTEMPTS + " attempts. " + failure, cause);
            }
            long backoff = (rateLimited ? RATE_LIMIT_BACKOFF_MS : BASE_BACKOFFS_MS) * (1L << (attempt - 1))
                    + ThreadLocalRandom.current().nextLong(500);
            log.warn("{} (attempt {}), retrying in {} ms", failure, attempt, backoff);
            Thread.sleep(backoff);
        }
    }
}