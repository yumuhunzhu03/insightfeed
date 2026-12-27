package com.yumu.insightfeed.service;

/**
 * An LLM call or response-parsing failure.
 *
 * <p>Messages must never contain the API key or request headers; they
 * are safe to log and to surface in counts-only API responses.
 */
public class LlmException extends RuntimeException {

    public LlmException(String message) {
        super(message);
    }

    public LlmException(String message, Throwable cause) {
        super(message, cause);
    }
}
