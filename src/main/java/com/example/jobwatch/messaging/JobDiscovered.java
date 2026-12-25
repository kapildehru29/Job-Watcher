package com.example.jobwatch.messaging;

// Message on jobs.discovered. description can be null if the detail fetch failed.
public record JobDiscovered(long jobId, String portal, String title, String location, String url,
        String description) {
}
