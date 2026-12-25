package com.example.jobwatch.persistence;

import com.example.jobwatch.scorer.JobScore;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ScoreRepository {

    public record Score(int score, String reason) {
    }

    private final JdbcClient jdbc;

    private final ObjectMapper mapper;

    public ScoreRepository(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    // A redelivered message leaves the first score in place.
    public void saveIfAbsent(long jobId, JobScore score, String model) {
        jdbc.sql("""
                INSERT INTO job_scores (job_id, score, reason, details, model)
                VALUES (:jobId, :score, :reason, CAST(:details AS jsonb), :model)
                ON CONFLICT (job_id) DO NOTHING
                """)
                .param("jobId", jobId)
                .param("score", score.score())
                .param("reason", score.reason())
                .param("details", toJson(score))
                .param("model", model)
                .update();
    }

    public boolean exists(long jobId) {
        return jdbc.sql("SELECT count(*) FROM job_scores WHERE job_id = :jobId")
                .param("jobId", jobId)
                .query(Integer.class)
                .single() > 0;
    }

    private String toJson(JobScore score) {
        try {
            return mapper.writeValueAsString(score);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialise score", e);
        }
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
