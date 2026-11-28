package com.doconsult.server.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OpenAiClientTest {

    /** Transport that replays scripted responses (or exceptions) and records calls. */
    static class ScriptedTransport implements OpenAiClient.Transport {
        final Deque<Object> script = new ArrayDeque<>();
        int calls = 0;
        String lastUrl;

        @Override
        public OpenAiClient.Response post(String url, String apiKey, String body, Duration timeout) throws java.io.IOException {
            calls++;
            lastUrl = url;
            Object next = script.removeFirst();
            if (next instanceof java.io.IOException e) throw e;
            return (OpenAiClient.Response) next;
        }
    }

    private final List<Long> sleeps = new ArrayList<>();

    private OpenAiClient client(ScriptedTransport t, String key) {
        return new OpenAiClient(t, sleeps::add, new ObjectMapper(), key, "https://api.example.test/v1/",
                Duration.ofSeconds(5), 3, 100);
    }

    private static OpenAiClient.Response resp(int status, String body) {
        return new OpenAiClient.Response(status, body, Optional.empty());
    }

    @Test
    void retriesOn429And5xxThenSucceeds() {
        ScriptedTransport t = new ScriptedTransport();
        t.script.add(resp(429, "{\"error\":{\"code\":\"rate_limit_exceeded\",\"message\":\"slow down\"}}"));
        t.script.add(resp(503, "{\"error\":{\"message\":\"overloaded\"}}"));
        t.script.add(resp(200, "{\"status\":\"completed\"}"));

        String body = client(t, "sk-test").createResponse("{}");

        assertThat(body).contains("completed");
        assertThat(t.calls).isEqualTo(3);
        assertThat(t.lastUrl).isEqualTo("https://api.example.test/v1/responses");
        assertThat(sleeps).hasSize(2);
        assertThat(sleeps.get(1)).isGreaterThanOrEqualTo(sleeps.get(0) - 50); // exponential (with jitter)
    }

    @Test
    void retriesOnTimeout() {
        ScriptedTransport t = new ScriptedTransport();
        t.script.add(new HttpTimeoutException("request timed out"));
        t.script.add(resp(200, "ok"));
        assertThat(client(t, "sk-test").createResponse("{}")).isEqualTo("ok");
        assertThat(t.calls).isEqualTo(2);
    }

    @Test
    void doesNotRetryClientErrors() {
        ScriptedTransport t = new ScriptedTransport();
        t.script.add(resp(400, "{\"error\":{\"code\":\"invalid_request_error\",\"message\":\"bad file\"}}"));
        assertThatThrownBy(() -> client(t, "sk-test").createResponse("{}"))
                .isInstanceOf(OpenAiException.class)
                .hasMessageContaining("400")
                .hasMessageContaining("bad file");
        assertThat(t.calls).isEqualTo(1);
        assertThat(sleeps).isEmpty();
    }

    @Test
    void doesNotRetryExhaustedQuota() {
        ScriptedTransport t = new ScriptedTransport();
        t.script.add(resp(429, "{\"error\":{\"code\":\"insufficient_quota\",\"message\":\"quota\"}}"));
        assertThatThrownBy(() -> client(t, "sk-test").createResponse("{}")).isInstanceOf(OpenAiException.class);
        assertThat(t.calls).isEqualTo(1);
    }

    @Test
    void givesUpAfterMaxRetries() {
        ScriptedTransport t = new ScriptedTransport();
        for (int i = 0; i < 4; i++) t.script.add(resp(500, "{}"));
        assertThatThrownBy(() -> client(t, "sk-test").createResponse("{}"))
                .isInstanceOf(OpenAiException.class)
                .satisfies(e -> assertThat(((OpenAiException) e).getStatus()).isEqualTo(500));
        assertThat(t.calls).isEqualTo(4); // 1 try + 3 retries
    }

    @Test
    void honorsRetryAfterHeader() {
        ScriptedTransport t = new ScriptedTransport();
        t.script.add(new OpenAiClient.Response(429, "{}", Optional.of("7")));
        t.script.add(resp(200, "ok"));
        client(t, "sk-test").createResponse("{}");
        assertThat(sleeps).containsExactly(7000L);
    }

    @Test
    void errorsNeverContainTheApiKey() {
        ScriptedTransport t = new ScriptedTransport();
        t.script.add(resp(401, "{\"error\":{\"message\":\"Incorrect API key provided: masked-key-123\"}}"));
        // OpenAI echoes a masked key in this message; we only pass through its message text, never our key
        assertThatThrownBy(() -> client(t, "test-key-must-not-leak").createResponse("{}"))
                .isInstanceOf(OpenAiException.class)
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("test-key-must-not-leak"));
    }

    @Test
    void notConfiguredWithoutKey() {
        ScriptedTransport t = new ScriptedTransport();
        OpenAiClient c = client(t, "");
        assertThat(c.isConfigured()).isFalse();
        assertThatThrownBy(() -> c.createResponse("{}")).isInstanceOf(OpenAiException.class);
        assertThat(t.calls).isZero();
    }
}
