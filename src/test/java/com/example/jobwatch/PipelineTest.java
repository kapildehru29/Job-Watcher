package com.example.jobwatch;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

import com.example.jobwatch.messaging.Topics;
import com.example.jobwatch.model.JobPosting;
import com.example.jobwatch.persistence.JobRepository;
import com.example.jobwatch.service.DiscoveryPublisher;
import com.example.jobwatch.scorer.JobScore;
import com.example.jobwatch.scorer.JobScorer;
import com.example.jobwatch.scorer.SeniorityFit;
import com.example.jobwatch.service.PollService;

// Whole pipeline against throw-away Postgres and Kafka containers.
@SpringBootTest
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class PipelineTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    @ServiceConnection
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:3.9.1");

    // Mocked so the test never calls real job portals.
    @MockitoBean
    PollService pollService;

    // Fixed answer, so the test needs neither Ollama nor resume.md.
    @MockitoBean
    JobScorer scorer;

    // Mocked so the test never calls the real Telegram.
    @MockitoBean
    com.example.jobwatch.notifier.TelegramClient telegram;

    @Autowired
    JobRepository repository;
    @Autowired
    DiscoveryPublisher discoveryPublisher;
    @Autowired
    KafkaTemplate<String, String> template;
    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void fakeScorer() {
        when(scorer.score(any())).thenReturn(
                new JobScore(85, List.of("Java"), List.of("Kafka"), SeniorityFit.GOOD, "fake"));
        when(scorer.modelName()).thenReturn("fake-model");
        when(telegram.configured()).thenReturn(true);
    }

    @Test
    void newJobIsScoredAndNotifiedOnceEvenIfDeliveredTwice(CapturedOutput output) throws Exception {
        repository.insertIfNew("acme",
                new JobPosting("1", "Backend Engineer", "Pune", "today", "http://x/1"), true, "NEW",
                "Needs Java and Spring", java.time.LocalDate.now());
        long id = jdbc.sql("SELECT id FROM jobs WHERE external_id = '1'").query(Long.class).single();

        discoveryPublisher.publishPending();
        waitUntil(() -> !org.mockito.Mockito.mockingDetails(telegram).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("send")).toList().isEmpty());

        // Same message again, as Kafka may do after a crash.
        template.send(Topics.DISCOVERED, "" + id, """
                {"jobId":%d,"portal":"acme","title":"Backend Engineer","location":"Pune","url":"http://x/1"}
                """.formatted(id)).get();
        waitUntil(() -> records(Topics.SCORED).size() == 2);
        Thread.sleep(2000);

        // Exactly one Telegram message, although the job was delivered twice.
        verify(telegram, times(1)).send(org.mockito.ArgumentMatchers.contains("85/100  Backend Engineer"));
        // Redelivery must not call the LLM a second time.
        verify(scorer, times(1)).score(any());
        // The description fetched by the poller reaches the scorer through Kafka.
        verify(scorer).score(org.mockito.ArgumentMatchers.argThat(
                j -> "Needs Java and Spring".equals(j.description())));
        // And the job shows up on the board with its apply link.
        assertThat(jdbc.sql("SELECT count(*) FROM job_board WHERE apply_link = 'http://x/1'")
                .query(Integer.class).single()).isEqualTo(1);
        // The structured answer is stored as JSONB and can be queried.
        assertThat(jdbc.sql("SELECT details->>'seniorityFit' FROM job_scores WHERE job_id = :id")
                .param("id", id).query(String.class).single()).isEqualTo("GOOD");
        assertThat(repository.findUnpublished()).isEmpty();
    }

    @Test
    void badJsonGoesToDeadLetterTopic() throws Exception {
        template.send(Topics.DISCOVERED, "bad", "not json").get();

        waitUntil(() -> records(Topics.DISCOVERED + Topics.DEAD_LETTER_SUFFIX).contains("not json"));
    }

    @Test
    void messageThatKeepsFailingIsRetriedThenDeadLettered() throws Exception {
        // No such job row, so saving the score fails on the foreign key every time.
        String orphan = """
                {"jobId":999999,"portal":"acme","title":"t","location":"l","url":"u"}""";
        template.send(Topics.DISCOVERED, "999999", orphan).get();

        waitUntil(() -> records(Topics.DISCOVERED + Topics.DEAD_LETTER_SUFFIX).contains(orphan));
    }

    private List<String> records(String topic) {
        Map<String, Object> props = KafkaTestUtils.consumerProps(
                kafka.getBootstrapServers(), "test-" + System.nanoTime(), "false");
        try (Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(
                props, new StringDeserializer(), new StringDeserializer()).createConsumer()) {
            consumer.subscribe(List.of(topic));
            List<String> values = new ArrayList<>();
            long end = System.currentTimeMillis() + 3000;
            while (System.currentTimeMillis() < end) {
                consumer.poll(Duration.ofMillis(200)).forEach(r -> values.add(r.value()));
            }
            return values;
        }
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long end = System.currentTimeMillis() + 40_000;
        while (!condition.getAsBoolean()) {
            assertThat(System.currentTimeMillis()).as("timed out waiting").isLessThan(end);
            Thread.sleep(200);
        }
    }
}
