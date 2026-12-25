package com.example.jobwatch.notifier;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

// Sends a text message through the Telegram Bot API: one HTTPS POST with JSON,
// like calling any REST endpoint from Spring.
@Component
public class TelegramClient {

    private final NotifierProperties.Telegram config;
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public TelegramClient(NotifierProperties properties) {
        this.config = properties.telegram();
    }

    public boolean configured() {
        return config.configured();
    }

    // Throws if Telegram does not accept the message, so Kafka redelivers it instead of losing it.
    public void send(String text) {
        try {
            // Plain text (no parse_mode), so job titles with * or _ cannot break the message.
            String body = mapper.writeValueAsString(Map.of("chat_id", config.chatId(), "text", text));
            HttpRequest request = HttpRequest
                    .newBuilder(URI.create(config.baseUrl() + "/bot" + config.token() + "/sendMessage"))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                // The URL holds the bot token, so it is left out of the message.
                throw new IllegalStateException("Telegram returned HTTP " + response.statusCode()
                        + ": " + response.body());
            }
        } catch (IOException | JacksonException e) {
            throw new IllegalStateException("Could not reach Telegram: " + e.getClass().getSimpleName(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while sending to Telegram", e);
        }
    }
}
