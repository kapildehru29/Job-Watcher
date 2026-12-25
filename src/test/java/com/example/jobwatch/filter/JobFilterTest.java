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
                    List.of("intern", "manager"),
                    3),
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

    private static JobPosting postedOn(String postedOn) {
        return new JobPosting("id", "Backend Engineer", "Pune", postedOn, "http://x");
    }

    @Test
    void recentPostingsAreFresh() {
        assertThat(filter.isFresh(postedOn("Posted Today"))).isTrue();
        assertThat(filter.isFresh(postedOn("Posted Yesterday"))).isTrue();
        assertThat(filter.isFresh(postedOn("Posted 3 Days Ago"))).isTrue();
    }

    @Test
    void oldPostingsAreNotFresh() {
        assertThat(filter.isFresh(postedOn("Posted 4 Days Ago"))).isFalse();
        assertThat(filter.isFresh(postedOn("Posted 30+ Days Ago"))).isFalse();
    }

    @Test
    void anAgeWeCannotReadIsKept() {
        assertThat(filter.isFresh(postedOn(""))).isTrue();
        assertThat(filter.isFresh(postedOn("sometime"))).isTrue();
    }

    @Test
    void multiLocationListingsAreJudgedByTheirRealOffices() {
        assertThat(filter.isMultiLocation("3 Locations")).isTrue();
        assertThat(filter.isMultiLocation("Pune")).isFalse();
        assertThat(filter.anyLocationAllowed(List.of("Pune, India", "Bengaluru, India"))).isTrue();
        assertThat(filter.anyLocationAllowed(List.of("Pune, India"))).isFalse();
    }

    @Test
    void usesTheExactPostedDateWhenTheSourceGivesOne() {
        var fresh = new JobPosting("1", "Engineer", "Bengaluru", "", "http://x", "", "text",
                java.time.LocalDate.now().minusDays(2));
        var old = new JobPosting("2", "Engineer", "Bengaluru", "", "http://x", "", "text",
                java.time.LocalDate.now().minusDays(10));

        assertThat(filter.isFresh(fresh)).isTrue();
        assertThat(filter.isFresh(old)).isFalse();
    }
}
