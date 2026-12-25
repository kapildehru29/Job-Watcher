package com.example.jobwatch.scorer;

import com.example.jobwatch.messaging.JobDiscovered;

// Seam between the Kafka listener and the LLM, so tests can swap the LLM out.
public interface JobScorer {

    // Throws ScoringException if the model fails, times out or returns nonsense.
    JobScore score(JobDiscovered job);

    String modelName();
}
