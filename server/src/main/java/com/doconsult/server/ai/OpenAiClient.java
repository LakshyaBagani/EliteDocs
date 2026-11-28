package com.doconsult.server.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Minimal OpenAI Responses API client with timeouts and retries (429 / 5xx / network errors,
 * exponential backoff with jitter, honoring Retry-After).
 */
@Component
@Slf4j
public class OpenAiClient {

    /** HTTP layer, replaceable in tests. */
    public interface Transport {
        Response post(String url, String apiKey, String body, Duration timeout) throws IOException, InterruptedException;
    }

    public record Response(int status, String body, Optional<String> retryAfter) {
    }

    /** Sleep hook, replaceable in tests. */
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    static final long MAX_BACKOFF_MS = 30_000;

    private final Transport transport;
    private final Sleeper sleeper;
    private final ObjectMapper mapper;
    private final String apiKey;
    private final String baseUrl;
    private final Duration timeout;
    private final int maxRetries;
    private final long baseBackoffMs;

    @Autowired
    public OpenAiClient(ObjectMapper mapper,
                        @Value("${app.openai.api-key:}") String apiKey,
                        @Value("${app.openai.base-url:https://api.openai.com/v1}") String baseUrl,
                        @Value("${app.openai.timeout-seconds:90}") long timeoutSeconds,
                        @Value("${app.openai.max-retries:3}") int maxRetries) {
        this(new HttpTransport(), Thread::sleep, mapper, apiKey, baseUrl, Duration.ofSeconds(timeoutSeconds),
                maxRetries, 1000);
    }

    OpenAiClient(Transport transport, Sleeper sleeper, ObjectMapper mapper, String apiKey, String baseUrl,
                 Duration timeout, int maxRetries, long baseBackoffMs) {
        this.transport = transport;
        this.sleeper = sleeper;
        this.mapper = mapper;
        this.apiKey = apiKey;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.timeout = timeout;
        this.maxRetries = maxRetries;
        this.baseBackoffMs = baseBackoffMs;
    }

    public boolean isConfigured() {
        return apiKey != null && !apiKey.isBlank();
    }

    /** POST /responses; returns the raw JSON body of a 2xx response. */
    public String createResponse(String requestJson) {
        if (!isConfigured()) {
            throw new OpenAiException("OpenAI API key is not configured", 0);
        }
        for (int attempt = 1; ; attempt++) {
            try {
                Response r = transport.post(baseUrl + "/responses", apiKey, requestJson, timeout);
                if (r.status() >= 200 && r.status() < 300) {
                    return r.body();
                }
                String error = errorMessage(r.body());
                boolean quotaExhausted = r.status() == 429 && error.contains("insufficient_quota");
                boolean retryable = (r.status() == 429 && !quotaExhausted) || r.status() >= 500;
                if (!retryable || attempt > maxRetries) {
                    throw new OpenAiException("OpenAI API error " + r.status() + ": " + error, r.status());
                }
                long wait = backoffMillis(attempt, r.retryAfter());
                log.warn("OpenAI returned {} (attempt {}/{}), retrying in {} ms", r.status(), attempt, maxRetries + 1, wait);
                sleeper.sleep(wait);
            } catch (IOException e) { // includes HttpTimeoutException
                if (attempt > maxRetries) {
                    throw new OpenAiException("OpenAI request failed: " + e.getClass().getSimpleName(), 0, e);
                }
                long wait = backoffMillis(attempt, Optional.empty());
                log.warn("OpenAI request failed with {} (attempt {}/{}), retrying in {} ms",
                        e.getClass().getSimpleName(), attempt, maxRetries + 1, wait);
                sleep(wait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new OpenAiException("OpenAI request interrupted", 0, e);
            }
        }
    }

    long backoffMillis(int attempt, Optional<String> retryAfter) {
        if (retryAfter.isPresent()) {
            try {
                long seconds = Long.parseLong(retryAfter.get().trim());
                return Math.min(Math.max(seconds, 0) * 1000, MAX_BACKOFF_MS);
            } catch (NumberFormatException ignored) {
                // HTTP-date form: fall back to exponential backoff
            }
        }
        long exp = baseBackoffMs * (1L << Math.min(attempt - 1, 10));
        long jitter = baseBackoffMs > 0 ? ThreadLocalRandom.current().nextLong(baseBackoffMs / 2 + 1) : 0;
        return Math.min(exp + jitter, MAX_BACKOFF_MS);
    }

    private void sleep(long millis) {
        try {
            sleeper.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OpenAiException("OpenAI request interrupted", 0, e);
        }
    }

    private String errorMessage(String body) {
        try {
            JsonNode error = mapper.readTree(body).path("error");
            String code = error.path("code").asText("");
            String message = error.path("message").asText("");
            String text = (code.isEmpty() ? "" : code + ": ") + message;
            return ReportAnalysisParser.truncate(text.isBlank() ? "no details" : text, 300);
        } catch (Exception e) {
            return "no details";
        }
    }

    static class HttpTransport implements Transport {
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

        @Override
        public Response post(String url, String apiKey, String body, Duration timeout)
                throws IOException, InterruptedException {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(timeout)
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), response.body(), response.headers().firstValue("retry-after"));
        }
    }
}
