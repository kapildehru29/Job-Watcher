package com.example.jobwatch.scorer;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.example.jobwatch.messaging.JobDiscovered;
import com.example.jobwatch.messaging.JobEventPublisher;
import com.example.jobwatch.messaging.JobScored;
import com.example.jobwatch.messaging.Topics;
import com.example.jobwatch.persistence.ScoreRepository;

@Component
public class ScorerListener {

    private final ScoreRepository scores;
    private final JobEventPublisher publisher;
    private final JobScorer scorer;

    public ScorerListener(ScoreRepository scores, JobEventPublisher publisher, JobScorer scorer) {
        this.scorer = scorer;
        this.scores = scores;
        this.publisher = publisher;
    }

    @KafkaListener(topics = Topics.DISCOVERED, groupId = "scorer")
    public void onDiscovered(JobDiscovered job) {
        // A redelivered message must not pay for a second (slow) LLM call.
        if (!scores.exists(job.jobId())) {
            scores.saveIfAbsent(job.jobId(), scorer.score(job), scorer.modelName());
        }

        // Publish even if the score already existed: an earlier attempt may have
        // saved it and then failed before publishing.
        ScoreRepository.Score saved = scores.find(job.jobId());
        publisher.publish(Topics.SCORED, job.jobId(),
                new JobScored(job.jobId(), job.title(), job.url(), saved.score(), saved.reason()));
    }
}
