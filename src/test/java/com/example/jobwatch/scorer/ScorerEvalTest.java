package com.example.jobwatch.scorer;

import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import com.example.jobwatch.messaging.JobDiscovered;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

// Compares the LLM's scores with your hand labels. It calls the real Ollama, so it
// only runs on request:   mvn test -Deval=true -Dtest=ScorerEvalTest
// The report is written to target/eval-report.md
@EnabledIfSystemProperty(named = "eval", matches = "true")
class ScorerEvalTest {

    private static final int APPLY_THRESHOLD = 60;
    private static final String MODEL = System.getProperty("eval.model", "qwen3:4b");

    record Row(int id, String portal, String title, String location, Integer label, Integer llm,
            SeniorityFit fit, long millis, String error) {
    }

    @Test
    void compareLlmScoresWithLabels() throws Exception {
        JsonNode jobs = new ObjectMapper()
                .readTree(getClass().getResourceAsStream("/eval/labelled-jobs.json")).get("jobs");
        OllamaJobScorer scorer = new OllamaJobScorer(chatModel(),
                Files.readString(Path.of(System.getProperty("eval.resume", "resume.md"))), MODEL);

        List<Row> rows = new ArrayList<>();
        for (JsonNode j : jobs) {
            var job = new JobDiscovered(j.get("id").asLong(), j.get("portal").asText(),
                    j.get("title").asText(), j.get("location").asText(), "", null);
            Integer label = j.get("label").isNull() ? null : j.get("label").asInt();
            long start = System.currentTimeMillis();
            try {
                JobScore s = scorer.score(job);
                rows.add(new Row(job.jobId() > 0 ? (int) job.jobId() : 0, job.portal(), job.title(),
                        job.location(), label, s.score(), s.seniorityFit(),
                        System.currentTimeMillis() - start, null));
            } catch (ScoringException e) {
                rows.add(new Row((int) job.jobId(), job.portal(), job.title(), job.location(), label,
                        null, null, System.currentTimeMillis() - start, e.getMessage()));
            }
        }
        Path out = Path.of("target/eval-report.md");
        Files.writeString(out, report(rows));
        System.out.println("Eval report written to " + out.toAbsolutePath());
    }

    private static OllamaChatModel chatModel() {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(120));
        var api = OllamaApi.builder().baseUrl("http://localhost:11434")
                .restClientBuilder(RestClient.builder().requestFactory(factory)).build();
        return OllamaChatModel.builder().ollamaApi(api)
                .defaultOptions(OllamaChatOptions.builder().model(MODEL).temperature(0.0).numCtx(6144).disableThinking().build())
                .build();
    }

    static String report(List<Row> rows) {
        var sb = new StringBuilder("# Scorer evaluation (" + MODEL + ")\n\n");
        sb.append("| # | Company | Title | Label | LLM | Diff | Seniority | Time |\n|---|---|---|---|---|---|---|---|\n");
        List<Row> both = rows.stream().filter(r -> r.label() != null && r.llm() != null).toList();
        for (Row r : rows) {
            String diff = r.label() != null && r.llm() != null ? String.valueOf(r.llm() - r.label()) : "";
            sb.append("| %d | %s | %s | %s | %s | %s | %s | %.1fs |\n".formatted(r.id(), r.portal(),
                    r.title().replace("|", "/"), r.label() == null ? "-" : r.label(),
                    r.llm() == null ? "FAILED" : r.llm(), diff, r.fit() == null ? "" : r.fit(),
                    r.millis() / 1000.0));
        }
        rows.stream().filter(r -> r.error() != null)
                .forEach(r -> sb.append("\n- FAILED #%d: %s".formatted(r.id(), r.error())));
        sb.append("\n");
        long failed = rows.stream().filter(r -> r.llm() == null).count();
        double avgSeconds = rows.stream().mapToLong(Row::millis).average().orElse(0) / 1000;
        sb.append("\n- Jobs: %d, failed calls: %d, average time per job: %.1fs\n".formatted(rows.size(), failed, avgSeconds));
        if (both.isEmpty()) {
            sb.append("- No labelled jobs yet: fill in `label` in src/test/resources/eval/labelled-jobs.json.\n");
            return sb.toString();
        }
        double mae = both.stream().mapToInt(r -> Math.abs(r.llm() - r.label())).average().orElse(0);
        long agree = both.stream().filter(r -> (r.llm() >= APPLY_THRESHOLD) == (r.label() >= APPLY_THRESHOLD)).count();
        sb.append("- Labelled and scored: %d\n".formatted(both.size()));
        sb.append("- Mean absolute error: %.1f points\n".formatted(mae));
        sb.append("- Apply/skip agreement at threshold %d: %d of %d (%.0f%%)\n".formatted(
                APPLY_THRESHOLD, agree, both.size(), 100.0 * agree / both.size()));
        sb.append("- Rank correlation (Spearman): %.2f\n".formatted(spearman(both)));
        return sb.toString();
    }

    // 1.0 = the LLM orders jobs exactly like you; 0 = unrelated; negative = reversed.
    static double spearman(List<Row> rows) {
        double[] a = ranks(rows.stream().map(r -> (double) r.label()).toList());
        double[] b = ranks(rows.stream().map(r -> (double) r.llm()).toList());
        double ma = java.util.Arrays.stream(a).average().orElse(0), mb = java.util.Arrays.stream(b).average().orElse(0);
        double num = 0, da = 0, db = 0;
        for (int i = 0; i < a.length; i++) {
            num += (a[i] - ma) * (b[i] - mb);
            da += (a[i] - ma) * (a[i] - ma);
            db += (b[i] - mb) * (b[i] - mb);
        }
        return da == 0 || db == 0 ? 0 : num / Math.sqrt(da * db);
    }

    // Average rank for ties.
    private static double[] ranks(List<Double> v) {
        Integer[] idx = new Integer[v.size()];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        java.util.Arrays.sort(idx, Comparator.comparingDouble(v::get));
        double[] r = new double[idx.length];
        for (int i = 0; i < idx.length; ) {
            int j = i;
            while (j + 1 < idx.length && v.get(idx[j + 1]).equals(v.get(idx[i]))) j++;
            for (int k = i; k <= j; k++) r[idx[k]] = (i + j) / 2.0 + 1;
            i = j + 1;
        }
        return r;
    }
}
