package com.example.jobwatch.persistence;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.example.jobwatch.messaging.JobDiscovered;
import com.example.jobwatch.model.JobPosting;

@Repository
public class JobRepository {

    private final JdbcClient jdbc;

    public JobRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public int countForPortal(String portal) {
        return jdbc.sql("SELECT COUNT(*) FROM jobs WHERE portal = :portal")
                .param("portal", portal)
                .query(Integer.class)
                .single();
    }

    public boolean insertIfNew(String portal, JobPosting job, boolean passedFilter, String status) {
        return insertIfNew(portal, job, passedFilter, status, null, null);
    }

    public boolean insertIfNew(String portal, JobPosting job, boolean passedFilter, String status,
            String description, LocalDate postedDate) {
        int rows = jdbc.sql("""
                INSERT INTO jobs (portal, external_id, title, location, posted_on,
                                  url, passed_filter, status, first_seen_at, description, posted_date)
                VALUES (:portal, :externalId, :title, :location, :postedOn,
                        :url, :passedFilter, :status, :firstSeenAt, :description, :postedDate)
                ON CONFLICT (portal, external_id) DO NOTHING
                """)
                .param("portal", portal)
                .param("externalId", job.externalId())
                .param("title", job.title())
                .param("location", job.location())
                .param("postedOn", job.postedOn())
                .param("url", job.url())
                .param("passedFilter", passedFilter)
                .param("status", status)
                .param("firstSeenAt", OffsetDateTime.now(ZoneOffset.UTC))
                .param("description", description)
                .param("postedDate", postedDate)
                .update();
        return rows == 1;
    }

    // A job waits for its description so it is scored on the real requirements. If the
    // description cannot be fetched for a day, it is scored on the title alone.
    public List<JobDiscovered> findUnpublished() {
        return jdbc.sql("""
                SELECT id AS job_id, portal, title, location, url, description
                FROM jobs
                WHERE status = 'NEW' AND passed_filter AND published_at IS NULL
                  AND (description IS NOT NULL OR first_seen_at < now() - interval '1 day')
                ORDER BY id
                """)
                .query(JobDiscovered.class)
                .list();
    }

    public void markPublished(long jobId) {
        jdbc.sql("UPDATE jobs SET published_at = now() WHERE id = :id")
                .param("id", jobId)
                .update();
    }

    public record Pending(long id, String portal, String title, String location, String url) {
    }

    // Candidates still waiting for their description, found by the next poll.
    public List<Pending> findMissingDescription() {
        return jdbc.sql("""
                SELECT id, portal, title, location, url
                FROM jobs
                WHERE status = 'NEW' AND passed_filter AND published_at IS NULL AND description IS NULL
                ORDER BY id
                """)
                .query(Pending.class)
                .list();
    }

    public void saveDetails(long jobId, String description, LocalDate postedDate) {
        jdbc.sql("UPDATE jobs SET description = :description, posted_date = COALESCE(:postedDate, posted_date) WHERE id = :id")
                .param("description", description)
                .param("postedDate", postedDate)
                .param("id", jobId)
                .update();
    }

    // Not a candidate after all (for example, none of its offices is in a wanted city).
    public void reject(long jobId) {
        jdbc.sql("UPDATE jobs SET passed_filter = FALSE WHERE id = :id")
                .param("id", jobId)
                .update();
    }
}
