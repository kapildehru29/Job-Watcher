package com.example.jobwatch.notifier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.example.jobwatch.messaging.JobScored;
import com.example.jobwatch.messaging.Topics;
import com.example.jobwatch.persistence.ScoreRepository;

@Component
public class NotifierListener {

    private static final Logger log = LoggerFactory.getLogger(NotifierListener.class);

    private final ScoreRepository scores;

    public NotifierListener(ScoreRepository scores) {
        this.scores = scores;
    }

    // Transactional: if sending throws, the claim is rolled back and the retry can send.
    @Transactional
    @KafkaListener(topics = Topics.SCORED, groupId = "notifier")
    public void onScored(JobScored job) {
        if (!scores.claimNotification(job.jobId())) {
            return;
        }
        // Stub until Phase 4 sends this to Telegram.
        log.info("NOTIFY score={} {} | {}", job.score(), job.title(), job.url());
    }
}
