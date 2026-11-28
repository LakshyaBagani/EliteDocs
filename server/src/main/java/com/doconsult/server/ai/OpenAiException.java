package com.doconsult.server.ai;

/** OpenAI call failed (after retries, or with a non-retryable error). Never contains the API key. */
public class OpenAiException extends RuntimeException {
    private final int status;

    public OpenAiException(String message, int status) {
        super(message);
        this.status = status;
    }

    public OpenAiException(String message, int status, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    /** HTTP status, or 0 if no response was received. */
    public int getStatus() {
        return status;
    }
}
