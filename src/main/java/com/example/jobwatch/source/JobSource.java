package com.example.jobwatch.source;

import java.util.List;

import com.example.jobwatch.config.JobWatchProperties.Portal;
import com.example.jobwatch.model.JobDetails;
import com.example.jobwatch.model.JobPosting;

// One kind of job site (Workday, Greenhouse, Lever). PollService only talks to this interface,
// like a Spring service depending on a repository interface rather than one database.
public interface JobSource {

    // Matches "type" in the portal config, e.g. "workday".
    String type();

    List<JobPosting> fetchAll(Portal portal) throws InterruptedException;

    // For sites whose listing has no text. Sources that put the text in the listing never get called here.
    default JobDetails fetchDetails(Portal portal, JobPosting job) throws InterruptedException {
        return new JobDetails(null, null);
    }

    default void pauseBetweenDetails() throws InterruptedException {
    }
}
