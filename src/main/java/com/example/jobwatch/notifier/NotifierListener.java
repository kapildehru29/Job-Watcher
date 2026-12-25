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
    private final TelegramClient telegram;
    private final NotifierProperties properties;

    public NotifierListener(ScoreRepository scores, TelegramClient telegram, NotifierProperties properties) {
        this.scores = scores;
        this.telegram = telegram;
        this.properties = properties;
    }

    // Transactional: if sending throws, the claim is rolled back and the retry can send.
    @Transactional
    @KafkaListener(topics = Topics.SCORED, groupId = "notifier")
    public void onScored(JobScored job) {
        if (job.score() < properties.minScore()) {
            log.info("Below threshold ({} < {}), not sent: {}", job.score(), properties.minScore(), job.title());
            return;
        }
        if (!telegram.configured()) {
            // Not claimed, so it can still be sent after the token is set up and the app restarted.
            log.info("NOTIFY (Telegram not configured) score={} {} | {}", job.score(), job.title(), job.url());
            return;
        }
        if (!scores.claimNotification(job.jobId())) {
            return;
        }
        telegram.send(message(job));
        log.info("Sent to Telegram: score={} {}", job.score(), job.title());
    }

    static String message(JobScored job) {
        return job.score() + "/100  " + job.title() + "\n" + job.reason() + "\n" + job.url();
    }
}
