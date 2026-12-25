package com.example.jobwatch.service;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.jobwatch.config.JobWatchProperties;
import com.example.jobwatch.config.JobWatchProperties.Portal;
import com.example.jobwatch.filter.JobFilter;
import com.example.jobwatch.model.JobDetails;
import com.example.jobwatch.model.JobPosting;
import com.example.jobwatch.persistence.JobRepository;
import com.example.jobwatch.resilience.PortalCircuitBreaker;
import com.example.jobwatch.source.JobSource;

@Service
public class PollService {

    private static final Logger log = LoggerFactory.getLogger(PollService.class);

    private final JobWatchProperties properties;
    private final Map<String, JobSource> sources;
    private final JobFilter filter;
    private final JobRepository repository;
    private final DiscoveryPublisher discoveryPublisher;
    private final TransactionTemplate transaction;
    private final PortalCircuitBreaker breaker;

    public PollService(JobWatchProperties properties, List<JobSource> sources,
                       JobFilter filter, JobRepository repository,
                       DiscoveryPublisher discoveryPublisher, TransactionTemplate transaction,
                       PortalCircuitBreaker breaker) {
        this.breaker = breaker;
        this.properties = properties;
        this.sources = sources.stream().collect(Collectors.toMap(JobSource::type, Function.identity()));
        this.filter = filter;
        this.repository = repository;
        this.discoveryPublisher = discoveryPublisher;
        this.transaction = transaction;
    }

    @Scheduled(initialDelay = 0, fixedDelayString = "${jobwatch.poll-interval}")
    public void poll() {
        for (Portal portal : properties.portals()) {
            if (breaker.isOpen(portal.name())) {
                log.info("[{}] skipped: circuit breaker is open", portal.name());
                continue;
            }
            try {
                pollPortal(portal);
                breaker.recordSuccess(portal.name());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.info("Polling interrupted, stopping this run");
                return;
            } catch (Exception e) {
                log.error("[{}] Poll failed", portal.name(), e);
                breaker.recordFailure(portal.name(), String.valueOf(e.getMessage()));
            }
        }
        try {
            fillMissingDescriptions();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        } catch (Exception e) {
            log.error("Fetching descriptions failed, will retry on the next poll", e);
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
        List<JobPosting> jobs = sourceFor(portal).fetchAll(portal);

        // All or nothing. A half-saved first run would no longer count as a first run,
        // and every job still missing would be reported as new.
        transaction.executeWithoutResult(status -> save(portal, jobs, baseline));
    }

    private JobSource sourceFor(Portal portal) {
        JobSource source = sources.get(portal.type());
        if (source == null) {
            throw new IllegalStateException("Portal " + portal.name() + " has unknown type '" + portal.type() + "'");
        }
        return source;
    }

    // Candidates are saved first, without text. This step then fetches each description,
    // outside any transaction, and retries on the next poll if Workday refuses. After one
    // failure a portal is left alone until the next poll, so a block does not get hammered.
    private void fillMissingDescriptions() throws InterruptedException {
        Set<String> failedPortals = new HashSet<>();
        boolean first = true;
        for (JobRepository.Pending pending : repository.findMissingDescription()) {
            Portal portal = properties.portals().stream()
                    .filter(p -> p.name().equals(pending.portal())).findFirst().orElse(null);
            if (portal == null || failedPortals.contains(portal.name()) || breaker.isOpen(portal.name())) {
                continue;
            }
            JobSource source = sourceFor(portal);
            if (!first) {
                source.pauseBetweenDetails();
            }
            first = false;

            var job = new JobPosting("", pending.title(), pending.location(), "", pending.url(),
                    portal.externalPathOf(pending.url()));
            JobDetails details = source.fetchDetails(portal, job);
            if (details.description() == null) {
                failedPortals.add(portal.name());
                breaker.recordFailure(portal.name(), "no job description returned for " + pending.url());
                continue;
            }
            // "3 Locations" says nothing about where; the detail API lists the offices.
            if (filter.isMultiLocation(pending.location()) && !details.locations().isEmpty()
                    && !filter.anyLocationAllowed(details.locations())) {
                repository.reject(pending.id());
                continue;
            }
            repository.saveDetails(pending.id(), details.description(), details.postedDate());
        }
    }

    // From "Posted 3 Days Ago". The exact date from the detail API replaces it later.
    private static LocalDate estimatedPostedDate(JobPosting job) {
        if (job.postedDate() != null) {
            return job.postedDate();
        }
        Integer age = JobFilter.ageInDays(job);
        return age == null ? null : LocalDate.now().minusDays(age);
    }

    private boolean isCandidate(JobPosting job) {
        return filter.passes(job) && filter.isFresh(job);
    }

    private void save(Portal portal, List<JobPosting> jobs, boolean baseline) {
        int inserted = 0;
        int candidates = 0;
        for (JobPosting job : jobs) {
            boolean passed = isCandidate(job);
            // The first run only skips old jobs. Fresh candidates are scored from the start.
            String status = baseline && !passed ? "BASELINE" : "NEW";

            if (!repository.insertIfNew(portal.name(), job, passed, status,
                    passed ? job.description() : null, estimatedPostedDate(job))) {
                continue;
            }
            inserted++;

            if (passed) {
                candidates++;
                log.info("NEW CANDIDATE [{}] {} | {} | {} | {}", portal.name(),
                        job.title(), job.location(), job.postedOn(), job.url());
            }
        }

        log.info("[{}] fetched={} inserted={} candidates={} baseline={}",
                portal.name(), jobs.size(), inserted, candidates, baseline);
    }
}