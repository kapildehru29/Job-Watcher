package com.example.jobwatch.model;

import java.time.LocalDate;
import java.util.List;

// What the Workday detail API adds to a listing. Any part may be missing.
// locations: every office the job is open in (a listing may just say "3 Locations").
public record JobDetails(String description, LocalDate postedDate, List<String> locations) {

    public JobDetails(String description, LocalDate postedDate) {
        this(description, postedDate, List.of());
    }
}
