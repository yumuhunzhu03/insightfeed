package com.yumu.insightfeed.service;

/** Correlates a synchronous provider request/each HTTP retry with the durable article lease. */
final class LlmRequestContext implements AutoCloseable {
    record Claim(long articleId, String claimId) {}
    private static final ThreadLocal<Claim> CLAIM = new ThreadLocal<>();
    private final Claim previous;
    LlmRequestContext(long articleId, String claimId) {
        previous = CLAIM.get();
        CLAIM.set(new Claim(articleId, claimId));
    }
    static Claim current() { return CLAIM.get(); }
    @Override public void close() {
        if (previous == null) CLAIM.remove(); else CLAIM.set(previous);
    }
}
