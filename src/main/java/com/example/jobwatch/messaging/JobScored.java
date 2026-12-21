package com.example.jobwatch.messaging;

// Message on jobs.scored.
public record JobScored(long jobId, String title, String url, int score, String reason) {
}
