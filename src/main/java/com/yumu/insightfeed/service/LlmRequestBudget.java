package com.yumu.insightfeed.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.sql.Timestamp;
import java.util.UUID;
import java.util.concurrent.Semaphore;

/** Persistent per-UTC-day reservations. Every HTTP attempt, including retries,
 * reserves budget before sending. Unknown provider usage is never treated as free. */
@Service
public class LlmRequestBudget {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final int maxRequests;
    private final long maxTokens;
    private final Semaphore parallel;
    private final int maxOutputTokens;

    public LlmRequestBudget(JdbcTemplate db, PlatformTransactionManager manager, Clock clock,
            @Value("${insightfeed.llm.daily-max-requests:20}") int maxRequests,
            @Value("${insightfeed.llm.daily-max-reserved-tokens:500000}") long maxTokens,
            @Value("${insightfeed.llm.max-concurrent:2}") int maxConcurrent,
            @Value("${insightfeed.llm.max-output-tokens:256}") int maxOutputTokens) {
        this.db = db; this.clock = clock;
        this.maxRequests = Math.max(0, maxRequests);
        this.maxTokens = Math.max(0, maxTokens);
        this.parallel = new Semaphore(Math.max(1, Math.min(8, maxConcurrent)));
        this.maxOutputTokens = Math.max(32, Math.min(1024, maxOutputTokens));
        tx = new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public int maxOutputTokens() { return maxOutputTokens; }

    public java.util.Map<String, Object> today() {
        LocalDate date = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        var rows = db.queryForList("SELECT reserved_requests, reserved_tokens FROM llm_daily_budget WHERE budget_date=?", date);
        var usage = db.queryForMap("""
            SELECT COUNT(*) AS request_count,
                   COALESCE(SUM(prompt_tokens),0) AS known_prompt_tokens,
                   COALESCE(SUM(completion_tokens),0) AS known_completion_tokens,
                   COALESCE(SUM(CASE WHEN prompt_tokens IS NULL OR completion_tokens IS NULL THEN 1 ELSE 0 END),0) AS unknown_usage_count
            FROM llm_request_usage WHERE budget_date=?
            """, date);
        java.util.Map<String,Object> result = new java.util.LinkedHashMap<>();
        result.put("utcDate", date);
        result.put("maxRequests", maxRequests);
        result.put("maxReservedTokens", maxTokens);
        result.put("reservedRequests", rows.isEmpty() ? 0 : rows.get(0).get("reserved_requests"));
        result.put("reservedTokens", rows.isEmpty() ? 0 : rows.get(0).get("reserved_tokens"));
        result.put("requestUsage", usage);
        return result;
    }

    public String begin(int reservedTokens) {
        if (reservedTokens <= 0 || reservedTokens > maxTokens || !parallel.tryAcquire())
            throw new LlmBudgetUnavailableException();
        try {
            LocalDate day = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
            String requestId = UUID.randomUUID().toString();
            LlmRequestContext.Claim claim = LlmRequestContext.current();
            for (int attempt = 0; attempt < 3; attempt++) {
                try {
                    tx.executeWithoutResult(status -> {
                        if (claim != null) {
                            var active = db.queryForList("""
                                SELECT id FROM article WHERE id=? AND summary_claim_id=?
                                  AND summary_claim_until>? AND summary_status IN ('PENDING','FAILED') FOR UPDATE
                                """, claim.articleId(), claim.claimId(), Timestamp.from(clock.instant()));
                            if (active.isEmpty()) throw new LlmOutcomeUnknownException(
                                    "Summary lease no longer active; administrator review required", null);
                        }
                        Integer exists = db.queryForObject(
                            "SELECT COUNT(*) FROM llm_daily_budget WHERE budget_date=?", Integer.class, day);
                        if (exists == null || exists == 0)
                            db.update("INSERT INTO llm_daily_budget VALUES (?,0,0)", day);
                        int updated = db.update("""
                            UPDATE llm_daily_budget SET reserved_requests=reserved_requests+1,
                            reserved_tokens=reserved_tokens+?
                            WHERE budget_date=? AND reserved_requests<? AND reserved_tokens<=?
                            """, reservedTokens, day, maxRequests, maxTokens - reservedTokens);
                        if (updated != 1) throw new LlmBudgetUnavailableException();
                        db.update("""
                            INSERT INTO llm_request_usage
                            (request_id,budget_date,started_at,reserved_tokens,outcome,article_id,claim_id)
                            VALUES (?,?,?,?,'STARTED',?,?)
                            """, requestId, day, Timestamp.from(clock.instant()), reservedTokens,
                                claim == null ? null : claim.articleId(), claim == null ? null : claim.claimId());
                    });
                    return requestId;
                } catch (DuplicateKeyException race) {
                    if (attempt == 2) throw race;
                }
            }
            throw new IllegalStateException("Could not reserve request");
        } catch (RuntimeException e) {
            parallel.release();
            throw e;
        }
    }

    public void finish(String id, String outcome, Integer promptTokens, Integer completionTokens) {
        if (id == null) return;
        try {
            db.update("""
                UPDATE llm_request_usage SET finished_at=?, outcome=?, prompt_tokens=?,completion_tokens=?
                WHERE request_id=? AND outcome='STARTED'
                """, Timestamp.from(clock.instant()), outcome, promptTokens, completionTokens, id);
        } catch (RuntimeException storageFailure) {
            throw new LlmOutcomeUnknownException(storageFailure);
        } finally {
            parallel.release();
        }
    }
}
