package com.example.jobwatch.board;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

class JobBoardTest {

    @Test
    void pageHasScoreClickableApplyLinkAndPostedAge() {
        var row = new JobBoard.Row(82, "GOOD", "Backend <Engineer>", "adobe", "Pune",
                LocalDate.of(2026, 12, 23), "https://x.example/job?a=1&b=2", "Strong Java match",
                "[\"Java\",\"Spring\"]", "[\"Kafka\"]");

        String html = JobBoard.render(List.of(row), LocalDate.of(2026, 12, 24));

        assertThat(html)
                .contains("<a href=\"https://x.example/job?a=1&amp;b=2\"")
                .contains("Backend &lt;Engineer&gt;")
                .contains(">82<")
                .contains("yesterday")
                .contains("Matches: Java, Spring")
                .contains("Missing: Kafka");
    }
}
