package com.yumu.insightfeed.service;

import java.time.Clock;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import com.yumu.insightfeed.repository.ArticleRepository;
import com.yumu.insightfeed.model.SummaryStatus;

@Service
public class SummaryRecoveryService {
    private final JdbcTemplate db;
    private final Clock clock;
    private final ArticleRepository articles;
    public SummaryRecoveryService(JdbcTemplate db, Clock clock, ArticleRepository articles) {
        this.db = db; this.clock = clock; this.articles = articles;
    }

    /** Administrative inspection; bounded, no content or secrets. */
    @Transactional
    public List<Map<String,Object>> blocked(long afterId) {
        articles.reconcileExpiredClaims(clock.instant(), SummaryStatus.UNCERTAIN);
        return db.queryForList("""
            SELECT id, summary_status, summary_attempts, summary_claim_id FROM article
            WHERE summary_status IN ('EXHAUSTED','UNCERTAIN') AND id > ? ORDER BY id LIMIT 100
            """, Math.max(0, afterId));
    }

    @Transactional
    public void requeue(long id, boolean acknowledgePotentialDuplicateCharge) {
        if (!acknowledgePotentialDuplicateCharge)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Explicit charge acknowledgement required");
        articles.reconcileExpiredClaims(clock.instant(), SummaryStatus.UNCERTAIN);
        var rows = db.queryForList("""
            SELECT summary_status, summary_attempts, summary_claim_id FROM article
            WHERE id=? FOR UPDATE
            """, id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Article not found");
        var row = rows.getFirst();
        String state = String.valueOf(row.get("summary_status"));
        if (!state.equals("EXHAUSTED") && !state.equals("UNCERTAIN"))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Article is not awaiting recovery");
        int changed = db.update("""
            UPDATE article SET summary_status='PENDING', summary_attempts=0, summary_claim_until=NULL,
                summary_claim_id=NULL, summary_next_retry_at=NULL, summary_last_error=NULL, row_version=row_version+1
            WHERE id=? AND (ai_summary IS NULL OR ai_summary='')
            """, id);
        if (changed != 1)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Article already summarized");
        db.update("""
            INSERT INTO summary_recovery_event(article_id, previous_status, previous_attempts,
                previous_claim_id, recovered_at) VALUES(?,?,?,?,?)
            """, id, state, row.get("summary_attempts"), row.get("summary_claim_id"), Timestamp.from(clock.instant()));
    }
}
