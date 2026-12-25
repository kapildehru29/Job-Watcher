package com.example.jobwatch.model;

public record JobPosting(
    String externalId,
    String title,
    String location,
    String postedOn,
    String url,
    // The part of the URL after the site name, e.g. /job/Pune/Engineer_R123. Needed for the detail API.
    String externalPath
) {
    public JobPosting(String externalId, String title, String location, String postedOn, String url) {
        this(externalId, title, location, postedOn, url, "");
    }
}
