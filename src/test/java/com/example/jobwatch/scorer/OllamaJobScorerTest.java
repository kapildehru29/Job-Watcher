package com.example.jobwatch.scorer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.example.jobwatch.messaging.JobDiscovered;

// Checks the guard rails around the LLM answer. No LLM is called here.
class OllamaJobScorerTest {

    private static final JobDiscovered JOB = new JobDiscovered(1, "acme", "Backend Engineer", "Pune", "u", null);

    @Test
    void validAnswerPassesAndNullListsBecomeEmpty() {
        JobScore result = OllamaJobScorer.validate(
                new JobScore(70, null, null, SeniorityFit.GOOD, "ok"), JOB);

        assertThat(result.score()).isEqualTo(70);
        assertThat(result.matchedSkills()).isEmpty();
        assertThat(result.missingSkills()).isEmpty();
    }

    @Test
    void scoreOutsideZeroToHundredIsRejected() {
        assertThatThrownBy(() -> OllamaJobScorer.validate(
                new JobScore(150, List.of(), List.of(), SeniorityFit.GOOD, "ok"), JOB))
                .isInstanceOf(ScoringException.class);
    }

    @Test
    void missingFieldsAreRejected() {
        assertThatThrownBy(() -> OllamaJobScorer.validate(
                new JobScore(50, List.of(), List.of(), null, "ok"), JOB))
                .isInstanceOf(ScoringException.class);
        assertThatThrownBy(() -> OllamaJobScorer.validate(null, JOB))
                .isInstanceOf(ScoringException.class);
    }

    @Test
    void aRamblingReasonIsCut() {
        JobScore result = OllamaJobScorer.validate(
                new JobScore(70, List.of(), List.of(), SeniorityFit.GOOD, "word ".repeat(200)), JOB);

        assertThat(result.reason()).hasSize(300).endsWith("...");
    }

    @Test
    void descriptionIsIncludedInThePromptWhenPresent() {
        var withText = new JobDiscovered(1, "acme", "Engineer", "Pune", "u", "Needs Kafka");

        assertThat(OllamaJobScorer.userPrompt(withText)).contains("Job description:").contains("Needs Kafka");
        assertThat(OllamaJobScorer.userPrompt(JOB)).doesNotContain("Job description");
    }

    @Test
    void scoreIsCappedWhenThereIsNoDescription() {
        var great = new JobScore(95, List.of(), List.of(), SeniorityFit.GOOD, "ok");
        var withText = new JobDiscovered(1, "acme", "Engineer", "Pune", "u", "Needs Java");

        assertThat(OllamaJobScorer.capWithoutDescription(great, JOB).score()).isEqualTo(70);
        assertThat(OllamaJobScorer.capWithoutDescription(great, withText).score()).isEqualTo(95);
    }
}
