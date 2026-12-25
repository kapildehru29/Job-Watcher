package com.example.jobwatch.model;

import java.time.LocalDate;

public record JobPosting(
    String externalId,
    String title,
    String location,
    String postedOn,
    String url,
    // The part of the URL after the site name, e.g. /job/Pune/Engineer_R123. Needed for the Workday detail API.
    String externalPath,
    // Greenhouse and Lever send the full text and exact date in the listing itself. Workday does not
    // (both are null there, and fetched later through the detail API).
    String description,
    LocalDate postedDate
) {
    public JobPosting(String externalId, String title, String location, String postedOn, String url) {
        this(externalId, title, location, postedOn, url, "", null, null);
    }

    public JobPosting(String externalId, String title, String location, String postedOn, String url,
            String externalPath) {
        this(externalId, title, location, postedOn, url, externalPath, null, null);
    }
}
