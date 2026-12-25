package com.example.jobwatch.scorer;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;

// What the LLM must return. Spring AI turns this record into a JSON schema and
// adds it to the prompt, then parses the model's reply back into this record.
public record JobScore(
        @JsonPropertyDescription("Overall fit between 0 and 100. 0 = hopeless, 100 = perfect")
        int score,
        @JsonPropertyDescription("Skills from the resume that this job likely needs")
        List<String> matchedSkills,
        @JsonPropertyDescription("Skills this job likely needs that the resume lacks")
        List<String> missingSkills,
        @JsonPropertyDescription("One of TOO_JUNIOR, GOOD, TOO_SENIOR: is the level right for the candidate")
        SeniorityFit seniorityFit,
        @JsonPropertyDescription("One short sentence explaining the score")
        String reason) {
}
