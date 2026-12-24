package com.example.jobwatch.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.example.jobwatch.messaging.JobDiscovered;
import com.example.jobwatch.messaging.JobEventPublisher;
import com.example.jobwatch.messaging.Topics;
import com.example.jobwatch.persistence.JobRepository;

@Service
public class DiscoveryPublisher {

    private static final Logger log = LoggerFactory.getLogger(DiscoveryPublisher.class);

    private final JobRepository repository;
    private final JobEventPublisher publisher;

    public DiscoveryPublisher(JobRepository repository, JobEventPublisher publisher) {
        this.repository = repository;
        this.publisher = publisher;
    }

    // Sends every new candidate that Kafka has not confirmed yet. A job is marked
    // only after the send succeeds, so a Kafka outage delays it but cannot lose it.
    public void publishPending() {
        for (JobDiscovered job : repository.findUnpublished()) {
            publisher.publish(Topics.DISCOVERED, job.jobId(), job);
            repository.markPublished(job.jobId());
            log.info("Published job {} to {}", job.jobId(), Topics.DISCOVERED);
        }
    }
}
