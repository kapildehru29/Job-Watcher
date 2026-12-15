package com.example.jobwatch.filter;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import com.example.jobwatch.config.JobWatchProperties;
import com.example.jobwatch.model.JobPosting;

@Component
public class JobFilter {

    private static final Pattern MULTI_LOCATION = Pattern.compile("\\d+ locations");

    private final List<Pattern> titleExcludes;
    private final List<String> locationKeywords;

    public JobFilter(JobWatchProperties properties) {
        this.titleExcludes = properties.filter().titleExcludeKeywords().stream()
                .map(keyword -> Pattern.compile("\\b" + Pattern.quote(lower(keyword)) + "\\b"))
                .toList();
        this.locationKeywords = properties.filter().locationKeyWords().stream()
                .map(JobFilter::lower)
                .toList();
    }

    public boolean passes(JobPosting job) {
        return titleAllowed(job.title()) && locationAllowed(job.location());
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