package com.example.jobwatch.scorer;

import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.ai.chat.client.AdvisorParams;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.example.jobwatch.messaging.JobDiscovered;

@Component
public class OllamaJobScorer implements JobScorer {

    // Small models ramble; the board and Telegram messages need a short line.
    private static final int MAX_REASON_CHARS = 300;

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
                    .user(userPrompt(job))
                    // qwen3 "thinks" out loud before answering: slow, and not needed here.
                    // These options are merged with the model settings from application.yml.
                    .options(OllamaChatOptions.builder().disableThinking())
                    // Ollama is given the JSON schema and can only produce matching JSON,
                    // instead of "please reply in JSON" in the prompt, which small models ignore.
                    .advisors(AdvisorParams.ENABLE_NATIVE_STRUCTURED_OUTPUT)
                    .call()
                    .entity(JobScore.class);
        } catch (RuntimeException e) {
            // Timeouts, connection errors and unparseable JSON all land here.
            throw new ScoringException("LLM call failed for job " + job.jobId(), e);
        }
        return capWithoutDescription(validate(result, job), job);
    }

    // Without the description the model is guessing from a title, so it may not be more
    // than fairly confident, however good the title sounds.
    static final int TITLE_ONLY_MAX_SCORE = 70;

    static JobScore capWithoutDescription(JobScore r, JobDiscovered job) {
        boolean hasDescription = job.description() != null && !job.description().isBlank();
        if (hasDescription || r.score() <= TITLE_ONLY_MAX_SCORE) {
            return r;
        }
        return new JobScore(TITLE_ONLY_MAX_SCORE, r.matchedSkills(), r.missingSkills(), r.seniorityFit(), r.reason());
    }

    static String userPrompt(JobDiscovered job) {
        String prompt = "Company: %s%nTitle: %s%nLocation: %s%n".formatted(job.portal(), job.title(), job.location());
        if (job.description() == null || job.description().isBlank()) {
            // Title only: the requirements are unknown, so say what titles imply.
            return prompt + """

                    There is no job description, so judge from the title only.
                    Titles with Senior, Sr, Principal, Staff, Lead, Architect, Manager or Consultant imply
                    5 or more years: set seniorityFit to TOO_SENIOR and score at most 35.
                    Roles in another specialty (machine learning, data science, mainframe, security,
                    networking, site reliability, front-end only, recruiting, sales) score at most 40.
                    """;
        }
        return prompt + "%nJob description:%n%s%n".formatted(job.description());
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
        String reason = r.reason().length() > MAX_REASON_CHARS
                ? r.reason().substring(0, MAX_REASON_CHARS - 3) + "..." : r.reason();
        return new JobScore(r.score(),
                r.matchedSkills() == null ? java.util.List.of() : r.matchedSkills(),
                r.missingSkills() == null ? java.util.List.of() : r.missingSkills(),
                r.seniorityFit(), reason);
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

                You see the company, job title and location, and usually the job description.
                Judge the fit from the description's requirements: required skills, years of
                experience and level. If there is no description, infer from the title and be
                conservative. List only skills that appear in the job, and never list a skill
                as missing if the resume already has it.

                The candidate has about 2.5 years of experience and is looking for backend work
                (Java, Spring Boot, microservices, middleware, platform or integration engineering).
                The experience a job asks for is the strongest signal:
                - Asks for 0-4 years, or gives no number for an engineer role: it fits.
                - Asks for 5 years: a stretch, score at most 45.
                - Asks for 6 or more years, or is a lead, principal, staff, architect or manager role:
                  score below 25 and set seniorityFit to TOO_SENIOR.
                - Asks for 0-1 years, a graduate or an intern: set seniorityFit to TOO_JUNIOR.

                Scoring guide:
                - 80-100: backend/Java/Spring role that asks for experience the candidate has.
                - 50-79: related engineering role, or a partly matching stack.
                - 20-49: weak match, such as a different specialty (mainframe, front-end only, data science).
                - 0-19: not an engineering job, or far too senior.
                Keep reason to one sentence of at most 25 words.
                """.formatted(resume);
    }
}
