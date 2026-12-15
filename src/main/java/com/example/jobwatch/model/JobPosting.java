package com.example.jobwatch.model;

public record JobPosting(
    String externalId,
    String title,
    String location,
    String postedOn,
    String url
) {}