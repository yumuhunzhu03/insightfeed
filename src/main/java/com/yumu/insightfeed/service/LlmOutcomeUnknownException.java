package com.yumu.insightfeed.service;
final class LlmOutcomeUnknownException extends LlmException {
    LlmOutcomeUnknownException(Throwable cause) {
        this("LLM attempt outcome could not be persisted; administrator review required", cause);
    }
    LlmOutcomeUnknownException(String message, Throwable cause) {
        super(message, cause);
    }
}
