package com.example.jobwatch.filter;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import com.example.jobwatch.config.JobWatchProperties;
import com.example.jobwatch.model.JobPosting;

@Component
public class JobFilter {

    private static final Pattern DAYS_AGO = Pattern.compile("(\\d+)(\\+?)\\s*days? ago");
    private static final Pattern MULTI_LOCATION = Pattern.compile("\\d+ locations");

    private final List<Pattern> titleExcludes;
    private final List<String> locationKeywords;
    private final int maxAgeDays;

    public JobFilter(JobWatchProperties properties) {
        this.titleExcludes = properties.filter().titleExcludeKeywords().stream()
                .map(keyword -> Pattern.compile("\\b" + Pattern.quote(lower(keyword)) + "\\b"))
                .toList();
        this.locationKeywords = properties.filter().locationKeywords().stream()
                .map(JobFilter::lower)
                .toList();
        this.maxAgeDays = properties.filter().maxAgeDays();
    }

    // Workday's list API only gives text like "Posted Today", "Posted 3 Days Ago" or
    // "Posted 30+ Days Ago". A job whose age we cannot read is kept rather than lost.
    public boolean isFresh(JobPosting job) {
        Integer age = ageInDays(job);
        return maxAgeDays <= 0 || age == null || age <= maxAgeDays;
    }

    // null if unreadable. "30+" counts as 31: at least 30 days, so older than any sensible limit.
    public static Integer ageInDays(JobPosting job) {
        // Sources with an exact date (Greenhouse, Lever) need no guessing from text.
        if (job.postedDate() != null) {
            return (int) Math.max(0, ChronoUnit.DAYS.between(job.postedDate(), LocalDate.now()));
        }
        String text = lower(job.postedOn());
        if (text.contains("today")) {
            return 0;
        }
        if (text.contains("yesterday")) {
            return 1;
        }
        Matcher days = DAYS_AGO.matcher(text);
        if (!days.find()) {
            return null;
        }
        return Integer.parseInt(days.group(1)) + days.group(2).length();
    }

    public boolean passes(JobPosting job) {
        return titleAllowed(job.title()) && locationAllowed(job.location());
    }

    // True for listings like "3 Locations", where the real offices are only known from the detail API.
    public boolean isMultiLocation(String location) {
        return MULTI_LOCATION.matcher(lower(location)).matches();
    }

    public boolean anyLocationAllowed(List<String> locations) {
        return locations.stream().map(JobFilter::lower)
                .anyMatch(text -> locationKeywords.stream().anyMatch(text::contains));
    }

    private boolean titleAllowed(String title) {
        String text = lower(title);
        return titleExcludes.stream().noneMatch(pattern -> pattern.matcher(text).find());
    }

    private boolean locationAllowed(String location) {
        String text = lower(location);
        return MULTI_LOCATION.matcher(text).matches()
                || locationKeywords.stream().anyMatch(text::contains);
    }

    private static String lower(String value) {
        return value.toLowerCase(Locale.ROOT);
    }
}