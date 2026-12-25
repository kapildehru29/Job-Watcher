package com.example.jobwatch.source;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

import com.example.jobwatch.config.JobWatchProperties.Portal;
import com.example.jobwatch.model.JobPosting;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// Greenhouse public board API: ONE request returns every job with its full description
// (content=true), so there is no paging and no per-job detail request.
@Component
public class GreenhouseSource implements JobSource {

    private static final Logger log = LoggerFactory.getLogger(GreenhouseSource.class);
    private static final String DEFAULT_HOST = "https://boards-api.greenhouse.io";

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final JsonGetClient http = new JsonGetClient(1000);

    @Override
    public String type() {
        return "greenhouse";
    }

    @Override
    public List<JobPosting> fetchAll(Portal portal) throws InterruptedException {
        String url = portal.hostOr(DEFAULT_HOST) + "/v1/boards/" + portal.board() + "/jobs?content=true";
        List<JobPosting> jobs = parse(http.get(url));
        log.info("[{}] greenhouse board '{}' lists {} jobs", portal.name(), portal.board(), jobs.size());
        return jobs;
    }

    List<JobPosting> parse(String body) {
        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (JacksonException e) {
            throw new SourceException("Response is not valid JSON", e);
        }
        if (!root.path("jobs").isArray()) {
            throw new SourceException("Response has no jobs array");
        }
        List<JobPosting> jobs = new ArrayList<>();
        for (JsonNode node : root.path("jobs")) {
            String id = node.path("id").asString("");
            String title = node.path("title").asString("");
            String url = node.path("absolute_url").asString("");
            if (id.isBlank() || title.isBlank() || url.isBlank()) {
                continue;
            }
            LocalDate posted = date(node.path("first_published").asString(""));
            if (posted == null) {
                posted = date(node.path("updated_at").asString(""));
            }
            // "content" is HTML that was itself HTML-escaped, so undo that layer first.
            String text = HtmlText.toText(HtmlUtils.htmlUnescape(node.path("content").asString("")));
            jobs.add(new JobPosting(id, title, node.path("location").path("name").asString(""),
                    posted == null ? "" : posted.toString(), url, "",
                    // Never null: a job that arrives with the text must not wait for a detail request.
                    text == null ? title : text, posted));
        }
        return jobs;
    }

    private static LocalDate date(String value) {
        try {
            return value.isBlank() ? null : OffsetDateTime.parse(value).toLocalDate();
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
