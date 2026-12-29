package com.yumu.insightfeed.service;

/** A local budget or concurrency gate prevented an HTTP request. */
public class LlmBudgetUnavailableException extends RuntimeException {
    public LlmBudgetUnavailableException() { super("Local LLM budget or concurrency limit reached"); }
}
