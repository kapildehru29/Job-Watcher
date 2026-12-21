package com.example.jobwatch.service;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.jobwatch.config.JobWatchProperties;
import com.example.jobwatch.config.JobWatchProperties.Portal;
import com.example.jobwatch.filter.JobFilter;
import com.example.jobwatch.model.JobPosting;
import com.example.jobwatch.persistence.JobRepository;
import com.example.jobwatch.workday.WorkdayClient;

@Service
public class PollService {

    private static final Logger log = LoggerFactory.getLogger(PollService.class);

    private final JobWatchProperties properties;
    private final WorkdayClient client;
    private final JobFilter filter;
    private final JobRepository repository;
    private final DiscoveryPublisher discoveryPublisher;
    private final TransactionTemplate transaction;

    public PollService(JobWatchProperties properties, WorkdayClient client,
                       JobFilter filter, JobRepository repository,
                       DiscoveryPublisher discoveryPublisher, TransactionTemplate transaction) {
        this.properties = properties;
        this.client = client;
        this.filter = filter;
        this.repository = repository;
        this.discoveryPublisher = discoveryPublisher;
        this.transaction = transaction;
    }

    @Scheduled(initialDelay = 0, fixedDelayString = "${jobwatch.poll-interval}")
    public void poll() {
        for (Portal portal : properties.portals()) {
            try {
                pollPortal(portal);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.info("Polling interrupted, stopping this run");
                return;
            } catch (Exception e) {
                log.error("[{}] Poll failed", portal.name(), e);
            }
        }
        try {
            discoveryPublisher.publishPending();
        } catch (Exception e) {
            log.error("Publishing failed, will retry on the next poll", e);
        }
    }

    private void pollPortal(Portal portal) throws InterruptedException {
        boolean baseline = repository.countForPortal(portal.name()) == 0;
        // Fetch outside the transaction: it can take minutes, and would hold a
        // database connection open for nothing.
        List<JobPosting> jobs = client.fetchAll(portal);

        // All or nothing. A half-saved first run would no longer count as a first run,
        // and every job still missing would be reported as new.
        transaction.executeWithoutResult(status -> save(portal, jobs, baseline));
    }

    private void save(Portal portal, List<JobPosting> jobs, boolean baseline) {
        int inserted = 0;
        int candidates = 0;
        for (JobPosting job : jobs) {
            boolean passed = filter.passes(job);
            String status = baseline ? "BASELINE" : "NEW";

            if (!repository.insertIfNew(portal.name(), job, passed, status)) {
                continue;
            }
            inserted++;

            if (!baseline && passed) {
                candidates++;
                log.info("NEW CANDIDATE [{}] {} | {} | {} | {}", portal.name(),
                        job.title(), job.location(), job.postedOn(), job.url());
            }
        }

        log.info("[{}] fetched={} inserted={} candidates={} baseline={}",
                portal.name(), jobs.size(), inserted, candidates, baseline);
    }
}