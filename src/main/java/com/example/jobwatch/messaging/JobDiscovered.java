package com.example.jobwatch.messaging;

// Message on jobs.discovered.
public record JobDiscovered(long jobId, String portal, String title, String location, String url) {
}
