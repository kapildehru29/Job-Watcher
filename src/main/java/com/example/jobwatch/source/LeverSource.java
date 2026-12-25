package com.example.jobwatch.source;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.example.jobwatch.config.JobWatchProperties.Portal;
import com.example.jobwatch.model.JobPosting;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// Lever public postings API: one request returns every job with its description.
@Component
public class LeverSource implements JobSource {

    private static final Logger log = LoggerFactory.getLogger(LeverSource.class);
    private static final String DEFAULT_HOST = "https://api.lever.co";

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final JsonGetClient http = new JsonGetClient(1000);

    @Override
    public String type() {
        return "lever";
    }

    @Override
    public List<JobPosting> fetchAll(Portal portal) throws InterruptedException {
        String url = portal.hostOr(DEFAULT_HOST) + "/v0/postings/" + portal.board() + "?mode=json";
        List<JobPosting> jobs = parse(http.get(url));
        log.info("[{}] lever company '{}' lists {} jobs", portal.name(), portal.board(), jobs.size());
        return jobs;
    }

    List<JobPosting> parse(String body) {
        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (JacksonException e) {
            throw new SourceException("Response is not valid JSON", e);
        }
        if (!root.isArray()) {
            throw new SourceException("Response is not a list of postings");
        }
        List<JobPosting> jobs = new ArrayList<>();
        for (JsonNode node : root) {
            String id = node.path("id").asString("");
            String title = node.path("text").asString("");
            String url = node.path("hostedUrl").asString("");
            if (id.isBlank() || title.isBlank() || url.isBlank()) {
                continue;
            }
            LocalDate posted = node.path("createdAt").isNumber()
                    ? Instant.ofEpochMilli(node.path("createdAt").asLong()).atZone(ZoneOffset.UTC).toLocalDate()
                    : null;
            String text = HtmlText.clean(description(node));
            jobs.add(new JobPosting(id, title, location(node.path("categories")),
                    posted == null ? "" : posted.toString(), url, "",
                    text == null ? title : text, posted));
        }
        return jobs;
    }

    // Lever splits the text into an intro, titled lists (responsibilities, requirements) and a footer.
    private static String description(JsonNode node) {
        StringBuilder text = new StringBuilder(node.path("descriptionPlain").asString(""));
        for (JsonNode list : node.path("lists")) {
            String items = HtmlText.toText(list.path("content").asString(""));
            text.append('\n').append(list.path("text").asString("")).append('\n')
                    .append(items == null ? "" : items);
        }
        return text.append('\n').append(node.path("additionalPlain").asString("")).toString();
    }

    // The main office plus any others, so a job open in "Bengaluru" and "London" matches either.
    private static String location(JsonNode categories) {
        Set<String> places = new LinkedHashSet<>();
        String main = categories.path("location").asString("");
        if (!main.isBlank()) {
            places.add(main);
        }
        for (JsonNode other : categories.path("allLocations")) {
            if (!other.asString("").isBlank()) {
                places.add(other.asString());
            }
        }
        return String.join("; ", places);
    }
}
