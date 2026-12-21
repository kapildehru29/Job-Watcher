package com.example.jobwatch.messaging;

public final class Topics {

    public static final String DISCOVERED = "jobs.discovered";
    public static final String SCORED = "jobs.scored";
    public static final String DEAD_LETTER_SUFFIX = ".dlt";

    private Topics() {
    }
}
