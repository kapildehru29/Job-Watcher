package com.example.jobwatch.notifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.example.jobwatch.messaging.JobScored;
import com.example.jobwatch.persistence.ScoreRepository;
import com.sun.net.httpserver.HttpServer;

class NotifierListenerTest {

    private final ScoreRepository scores = mock(ScoreRepository.class);
    private final TelegramClient telegram = mock(TelegramClient.class);
    private final NotifierListener listener =
            new NotifierListener(scores, telegram, new NotifierProperties(70, null));

    private static JobScored job(int score) {
        return new JobScored(7, "Backend Engineer", "http://x/7", score, "Good Java match");
    }

    @Test
    void sendsJobsAtOrAboveTheThreshold() {
        when(telegram.configured()).thenReturn(true);
        when(scores.claimNotification(7)).thenReturn(true);

        listener.onScored(job(70));

        verify(telegram).send("70/100  Backend Engineer\nGood Java match\nhttp://x/7");
    }

    @Test
    void ignoresJobsBelowTheThreshold() {
        when(telegram.configured()).thenReturn(true);

        listener.onScored(job(69));

        verify(telegram, never()).send(org.mockito.ArgumentMatchers.any());
        verify(scores, never()).claimNotification(7);
    }

    @Test
    void doesNotSendTwiceWhenTheMessageIsRedelivered() {
        when(telegram.configured()).thenReturn(true);
        when(scores.claimNotification(7)).thenReturn(false);

        listener.onScored(job(90));

        verify(telegram, never()).send(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void withoutATokenItOnlyLogsAndDoesNotClaim() {
        when(telegram.configured()).thenReturn(false);

        listener.onScored(job(90));

        verify(telegram, never()).send(org.mockito.ArgumentMatchers.any());
        verify(scores, never()).claimNotification(7);
    }

    @Test
    void telegramPostsJsonToTheBotEndpointAndRejectsErrors() throws IOException {
        List<String> seen = new ArrayList<>();
        int[] status = {200};
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            seen.add(exchange.getRequestURI() + " " + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] reply = "{\"ok\":false}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status[0], reply.length);
            exchange.getResponseBody().write(reply);
            exchange.close();
        });
        server.start();
        try {
            var config = new NotifierProperties.Telegram("TOKEN", "42", "http://127.0.0.1:" + server.getAddress().getPort());
            var client = new TelegramClient(new NotifierProperties(70, config));

            assertThat(client.configured()).isTrue();
            client.send("hello *world*");
            assertThat(seen).hasSize(1);
            assertThat(seen.get(0)).startsWith("/botTOKEN/sendMessage ")
                    .contains("\"chat_id\":\"42\"").contains("\"text\":\"hello *world*\"");

            status[0] = 400;
            assertThatThrownBy(() -> client.send("x")).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("HTTP 400").hasMessageNotContaining("TOKEN");
        } finally {
            server.stop(0);
        }
    }
}
