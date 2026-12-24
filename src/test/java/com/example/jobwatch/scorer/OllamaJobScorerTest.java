package com.example.jobwatch.scorer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.example.jobwatch.messaging.JobDiscovered;

// Checks the guard rails around the LLM answer. No LLM is called here.
class OllamaJobScorerTest {

    private static final JobDiscovered JOB = new JobDiscovered(1, "acme", "Backend Engineer", "Pune", "u");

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
}
