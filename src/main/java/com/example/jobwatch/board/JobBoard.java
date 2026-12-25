package com.example.jobwatch.board;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

import com.example.jobwatch.config.JobWatchProperties;

// Writes one HTML page with the recent, scored jobs, best first. Open it in a browser
// and click a title to apply. It reads the job_board view, so psql shows the same data.
@Component
public class JobBoard {

    private static final Logger log = LoggerFactory.getLogger(JobBoard.class);

    public record Row(int score, String seniority, String title, String company, String location,
            LocalDate postedDate, String applyLink, String reason, String matchedSkills, String missingSkills) {
    }

    private final JdbcClient jdbc;
    private final int maxAgeDays;
    private final Path file;

    public JobBoard(JdbcClient jdbc, JobWatchProperties properties,
            @Value("${jobwatch.board.path:data/job-board.html}") Path file) {
        this.jdbc = jdbc;
        this.maxAgeDays = properties.filter().maxAgeDays();
        this.file = file;
    }

    @Scheduled(initialDelay = 15_000, fixedDelay = 60_000)
    public void refresh() {
        try {
            Path parent = file.toAbsolutePath().getParent();
            Files.createDirectories(parent);
            Files.writeString(file, render(recentJobs(), LocalDate.now()));
        } catch (IOException | RuntimeException e) {
            log.warn("Could not update the job board {}: {}", file, e.toString());
        }
    }

    // A job with no known posting date counts as posted when it was scored.
    List<Row> recentJobs() {
        int days = maxAgeDays > 0 ? maxAgeDays : 36_500;
        return jdbc.sql("""
                SELECT score, seniority, title, company, location, posted_date, apply_link, reason,
                       matched_skills::text AS matched_skills, missing_skills::text AS missing_skills
                FROM job_board
                WHERE COALESCE(posted_date, scored_at::date) >= CURRENT_DATE - :days
                ORDER BY score DESC, COALESCE(posted_date, scored_at::date) DESC
                """)
                .param("days", days)
                .query(Row.class)
                .list();
    }

    static String render(List<Row> rows, LocalDate today) {
        var html = new StringBuilder("""
                <!DOCTYPE html><html><head><meta charset="utf-8"><meta http-equiv="refresh" content="60">
                <title>Job board</title>
                <style>
                body{font-family:system-ui,sans-serif;margin:24px;color:#222}
                table{border-collapse:collapse;width:100%}
                th,td{border-bottom:1px solid #ddd;padding:8px;text-align:left;vertical-align:top;font-size:14px}
                th{background:#f5f5f5}
                .score{font-weight:700;font-size:18px;text-align:center}
                .high{color:#157f3b}.mid{color:#a86a00}.low{color:#999}
                .small{color:#666;font-size:12px}
                </style></head><body>
                """);
        html.append("<h1>Job board</h1><p class=\"small\">%d recent jobs, best score first. Refreshes every minute.</p>"
                .formatted(rows.size()));
        html.append("<table><tr><th>Score</th><th>Job (click to apply)</th><th>Company</th><th>Location</th>"
                + "<th>Posted</th><th>Why</th></tr>\n");
        for (Row r : rows) {
            String level = r.score() >= 70 ? "high" : r.score() >= 50 ? "mid" : "low";
            html.append("<tr><td class=\"score %s\">%d</td>".formatted(level, r.score()));
            html.append("<td><a href=\"%s\" target=\"_blank\" rel=\"noopener\">%s</a><br><span class=\"small\">%s</span></td>"
                    .formatted(esc(r.applyLink()), esc(r.title()), esc(r.seniority())));
            html.append("<td>%s</td><td>%s</td><td>%s</td>".formatted(esc(r.company()), esc(r.location()), posted(r, today)));
            html.append("<td>%s<br><span class=\"small\">Matches: %s<br>Missing: %s</span></td></tr>\n".formatted(
                    esc(r.reason()), esc(skills(r.matchedSkills())), esc(skills(r.missingSkills()))));
        }
        return html.append("</table></body></html>").toString();
    }

    private static String posted(Row r, LocalDate today) {
        if (r.postedDate() == null) {
            return "unknown";
        }
        long days = today.toEpochDay() - r.postedDate().toEpochDay();
        return days <= 0 ? "today" : days == 1 ? "yesterday" : days + " days ago";
    }

    // The skills arrive as JSON text like ["Java","Spring"]; show them as a plain list.
    private static String skills(String json) {
        return json == null ? "" : json.replaceAll("[\\[\\]\"]", "").replace(",", ", ");
    }

    private static String esc(String value) {
        return value == null ? "" : HtmlUtils.htmlEscape(value);
    }
}
