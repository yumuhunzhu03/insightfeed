package com.yumu.insightfeed.model;

/**
 * Lifecycle of an article's LLM enrichment, stored as a string in
 * {@code article.summary_status} (Flyway V4).
 *
 * <ul>
 *   <li>{@link #PENDING} — never attempted (or not yet summarized);
 *       the initial state for every fetched article.</li>
 *   <li>{@link #SUCCEEDED} — {@code aiSummary} + tags were generated
 *       and stored; the article is never re-sent to the LLM.</li>
 *   <li>{@link #FAILED} — the last enrichment attempt failed. The
 *       article stays summary-less and therefore retryable: the next
 *       batch picks it up again.</li>
 * </ul>
 */
public enum SummaryStatus {
    PENDING,
    SUCCEEDED,
    FAILED,
    EXHAUSTED,
    UNCERTAIN
}
