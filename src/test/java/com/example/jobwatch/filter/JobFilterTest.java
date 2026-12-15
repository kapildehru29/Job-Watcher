package com.example.jobwatch.filter;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.example.jobwatch.config.JobWatchProperties;
import com.example.jobwatch.model.JobPosting;

class JobFilterTest {

    private final JobFilter filter = new JobFilter(new JobWatchProperties(
            Duration.ofHours(1), 0, 1,
            new JobWatchProperties.Filter(
                    List.of("Bengaluru", "Remote"),
                    List.of("intern", "manager")),
            List.of()));

    private static JobPosting job(String title, String location) {
        return new JobPosting("id", title, location, "Posted today", "http://x");
    }

    @Test
    void acceptsMatchingTitleAndLocation() {
        assertThat(filter.passes(job("Backend Engineer", "Bengaluru, India"))).isTrue();
    }

    @Test
    void locationMatchIsCaseInsensitive() {
        assertThat(filter.passes(job("Backend Engineer", "REMOTE - India"))).isTrue();
    }

    @Test
    void rejectsExcludedTitleKeyword() {
        assertThat(filter.passes(job("Engineering Manager", "Bengaluru"))).isFalse();
    }

    @Test
    void excludeKeywordsMatchWholeWordsOnly() {
        // "internal" contains "intern" but is not the word "intern"
        assertThat(filter.passes(job("Internal Tools Engineer", "Bengaluru"))).isTrue();
        assertThat(filter.passes(job("Software Intern", "Bengaluru"))).isFalse();
    }

    @Test
    void rejectsOtherLocations() {
        assertThat(filter.passes(job("Backend Engineer", "Austin, TX"))).isFalse();
    }

    @Test
    void allowsMultiLocationPostings() {
        assertThat(filter.passes(job("Backend Engineer", "3 Locations"))).isTrue();
    }
}
