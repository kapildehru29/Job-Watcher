package com.example.jobwatch.notifier;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "jobwatch.notifier")
public record NotifierProperties(
        // Jobs scoring below this are not sent.
        int minScore,
        Telegram telegram) {

    // token and chatId come from environment variables; empty means "Telegram is not set up".
    public record Telegram(String token, String chatId, String baseUrl) {

        public boolean configured() {
            return token != null && !token.isBlank() && chatId != null && !chatId.isBlank();
        }
    }
}
