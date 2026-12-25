package com.example.jobwatch.messaging;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.kafka.support.converter.RecordMessageConverter;
import org.springframework.kafka.support.converter.StringJacksonJsonMessageConverter;

import tools.jackson.databind.json.JsonMapper;

@Configuration
public class KafkaConfig {

    @Bean
    KafkaAdmin.NewTopics topics() {
        return new KafkaAdmin.NewTopics(
                topic(Topics.DISCOVERED),
                topic(Topics.DISCOVERED + Topics.DEAD_LETTER_SUFFIX),
                topic(Topics.SCORED),
                topic(Topics.SCORED + Topics.DEAD_LETTER_SUFFIX));
    }

    private static NewTopic topic(String name) {
        return TopicBuilder.name(name).partitions(1).replicas(1).build();
    }

    // Turns the JSON string into the record type of the listener's parameter.
    @Bean
    RecordMessageConverter messageConverter(JsonMapper mapper) {
        return new StringJacksonJsonMessageConverter(mapper);
    }

    // Spring Boot applies this to every @KafkaListener. A failed message is retried
    // after 1s, 2s and 4s, then moved to the dead-letter topic. Bad JSON cannot
    // succeed on retry, so it goes there at once.
    @Bean
    DefaultErrorHandler errorHandler(KafkaTemplate<String, String> kafka) {
        var recoverer = new DeadLetterPublishingRecoverer(kafka, (record, exception) ->
                new TopicPartition(record.topic() + Topics.DEAD_LETTER_SUFFIX, record.partition()));
        var backOff = new ExponentialBackOffWithMaxRetries(3);
        backOff.setInitialInterval(1000);
        backOff.setMultiplier(2);
        return new DefaultErrorHandler(recoverer, backOff);
    }
}
