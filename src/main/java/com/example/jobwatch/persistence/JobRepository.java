package com.example.jobwatch.persistence;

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
        int rows = jdbc.sql("""
                INSERT INTO jobs (portal, external_id, title, location, posted_on,
                                  url, passed_filter, status, first_seen_at)
                VALUES (:portal, :externalId, :title, :location, :postedOn,
                        :url, :passedFilter, :status, :firstSeenAt)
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
                .update();
        return rows == 1;
    }

    public List<JobDiscovered> findUnpublished() {
        return jdbc.sql("""
                SELECT id AS job_id, portal, title, location, url
                FROM jobs
                WHERE status = 'NEW' AND passed_filter AND published_at IS NULL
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
}