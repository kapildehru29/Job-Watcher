package com.example.jobwatch.scorer;

import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.ai.chat.client.AdvisorParams;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.example.jobwatch.messaging.JobDiscovered;

@Component
public class OllamaJobScorer implements JobScorer {

    private final ChatClient chat;
    private final String modelName;

    @Autowired
    public OllamaJobScorer(ChatModel model,
            @Value("${jobwatch.scorer.resume-path:resume.md}") Path resumePath,
            @Value("${spring.ai.ollama.chat.options.model}") String modelName) {
        this(model, readResume(resumePath), modelName);
    }

    public OllamaJobScorer(ChatModel model, String resume, String modelName) {
        this.modelName = modelName;
        this.chat = ChatClient.builder(model).defaultSystem(systemPrompt(resume)).build();
    }

    @Override
    public JobScore score(JobDiscovered job) {
        JobScore result;
        try {
            result = chat.prompt()
                    .user("""
                            Company: %s
                            Title: %s
                            Location: %s
                            """.formatted(job.portal(), job.title(), job.location()))
                    // Ollama is given the JSON schema and can only produce matching JSON,
                    // instead of "please reply in JSON" in the prompt, which small models ignore.
                    .advisors(AdvisorParams.ENABLE_NATIVE_STRUCTURED_OUTPUT)
                    .call()
                    .entity(JobScore.class);
        } catch (RuntimeException e) {
            // Timeouts, connection errors and unparseable JSON all land here.
            throw new ScoringException("LLM call failed for job " + job.jobId(), e);
        }
        return validate(result, job);
    }

    @Override
    public String modelName() {
        return modelName;
    }

    // A small model sometimes returns an empty or out-of-range answer. Reject
    // what we cannot trust (the error handler retries it), tidy what is harmless.
    static JobScore validate(JobScore r, JobDiscovered job) {
        if (r == null || r.seniorityFit() == null || r.reason() == null || r.reason().isBlank()) {
            throw new ScoringException("Incomplete LLM answer for job " + job.jobId() + ": " + r);
        }
        if (r.score() < 0 || r.score() > 100) {
            throw new ScoringException("Score out of range for job " + job.jobId() + ": " + r.score());
        }
        return new JobScore(r.score(),
                r.matchedSkills() == null ? java.util.List.of() : r.matchedSkills(),
                r.missingSkills() == null ? java.util.List.of() : r.missingSkills(),
                r.seniorityFit(), r.reason());
    }

    private static String readResume(Path path) {
        try {
            return Files.readString(path);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Cannot read resume at " + path.toAbsolutePath()
                    + " (set jobwatch.scorer.resume-path)", e);
        }
    }

    static String systemPrompt(String resume) {
        return """
                You rate how well a job posting fits one candidate. The candidate's resume:

                ---
                %s
                ---

                You only see the company, job title and location, not the full description.
                Infer the likely requirements from the title, and be conservative.

                Scoring guide:
                - 80-100: backend/Java/Spring role at a level the candidate (about 2.5 years of experience) can get.
                - 50-79: related engineering role, or a partly matching stack or level.
                - 20-49: weak match, such as a different specialty (mainframe, front-end only, data science).
                - 0-19: not an engineering job, or far too senior (director, VP, principal, architect, 10+ years).
                Set seniorityFit to TOO_SENIOR for lead, principal, staff, manager and above.
                """.formatted(resume);
    }
}
