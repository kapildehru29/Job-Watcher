package com.example.jobwatch.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ScoreRepository {

    public record Score(int score, String reason) {
    }

    private final JdbcClient jdbc;

    public ScoreRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // A redelivered message leaves the first score in place.
    public void saveIfAbsent(long jobId, int score, String reason) {
        jdbc.sql("""
                INSERT INTO job_scores (job_id, score, reason)
                VALUES (:jobId, :score, :reason)
                ON CONFLICT (job_id) DO NOTHING
                """)
                .param("jobId", jobId)
                .param("score", score)
                .param("reason", reason)
                .update();
    }

    public Score find(long jobId) {
        return jdbc.sql("SELECT score, reason FROM job_scores WHERE job_id = :jobId")
                .param("jobId", jobId)
                .query(Score.class)
                .single();
    }

    // True only for the first caller, so one job is never notified twice.
    public boolean claimNotification(long jobId) {
        return jdbc.sql("""
                UPDATE job_scores SET notified_at = now()
                WHERE job_id = :jobId AND notified_at IS NULL
                """)
                .param("jobId", jobId)
                .update() == 1;
    }
}
