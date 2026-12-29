package com.yumu.insightfeed.service;
import com.yumu.insightfeed.config.LlmProperties;
import com.yumu.insightfeed.model.*;
import com.yumu.insightfeed.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import java.time.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
class HardeningConcurrencyTest {
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager manager;
    @Autowired FeedSourceRepository sources;
    @Autowired ArticleRepository articles;
    @Test void twoCallersCannotClaimSameArticleAndBudgetPersists() throws Exception {
        articles.deleteAll(); sources.deleteAll();
        var source=sources.save(new FeedSource("Example","https://example.com/feed","tech"));
        var article=articles.save(new Article(source,"Example","https://example.com/article","one"));
        var calls=new AtomicInteger();
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        LlmClient stub=(title,content)->{
            calls.incrementAndGet(); entered.countDown();
            try { if(!release.await(5,TimeUnit.SECONDS)) throw new IllegalStateException(); }
            catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
            return new LlmClient.LlmSummary("Done", List.of("tech"));
        };
        var clock=Clock.fixed(Instant.parse("2026-12-28T09:00:00Z"),ZoneOffset.UTC);
        var props=new LlmProperties(true,"fake","https://example.com","mock",1000,false,1,0,0);
        var service=new SummaryService(articles,stub,props,clock);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()){
            var first=pool.submit(()->service.enrichById(article.getId()));
            assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            var second=pool.submit(()->service.enrichById(article.getId()));
            try { second.get(5,TimeUnit.SECONDS); } finally { release.countDown(); }
            first.get(5,TimeUnit.SECONDS);
        }
        assertThat(calls.get()).isEqualTo(1);
        assertThat(articles.findById(article.getId()).orElseThrow().getAiSummary()).isEqualTo("Done");
        // Dedicated synthetic date; no real provider.
        var budgetClock=Clock.fixed(Instant.parse("2090-01-01T00:00:00Z"),ZoneOffset.UTC);
        db.update("DELETE FROM llm_request_usage WHERE budget_date=?",LocalDate.of(2090,1,1));
        db.update("DELETE FROM llm_daily_budget WHERE budget_date=?",LocalDate.of(2090,1,1));
        var budget=new LlmRequestBudget(db,manager,budgetClock,2,500,1,64);
        String request=budget.begin(100);
        assertThatThrownBy(()->budget.begin(100)).isInstanceOf(LlmBudgetUnavailableException.class);
        budget.finish(request,"HTTP_200",50,20);
        var other=new LlmRequestBudget(db,manager,budgetClock,2,500,1,64);
        String id=other.begin(100); other.finish(id,"HTTP_429",null,null);
        assertThatThrownBy(()->budget.begin(100)).isInstanceOf(LlmBudgetUnavailableException.class);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM llm_request_usage WHERE budget_date=?", Integer.class,LocalDate.of(2090,1,1))).isEqualTo(2);
    }
    @Test void referencedSourceIsArchivedAndHistoryPreserved() {
        articles.deleteAll(); sources.deleteAll();
        var source = sources.save(new FeedSource("Example", "https://example.com/archived-feed", "tech"));
        articles.save(new Article(source,"News","https://example.com/history","archived-article"));
        var service = new FeedSourceService(sources,
                new FeedUrlValidator(new com.yumu.insightfeed.config.FetchProperties(1000,1000,"test",false,0,1024)),
                articles);
        service.delete(source.getId());
        assertThat(sources.findById(source.getId()).orElseThrow().isEnabled()).isFalse();
        assertThat(articles.count()).isEqualTo(1);
    }
    @Test void oldestFailedItemDoesNotBlockNewItem() {
        articles.deleteAll();sources.deleteAll();
        var source = sources.save(new FeedSource("Test","https://example.com/retry","tech"));
        articles.save(new Article(source, "old", "https://example.com/old", "old-hash"));
        articles.save(new Article(source, "new", "https://example.com/new", "new-hash"));
        var props = new LlmProperties(true,"fake","https://example.com","mock",1000,false,1,0,0);
        var time = Clock.fixed(Instant.parse("2026-12-28T09:00:00Z"), ZoneOffset.UTC);
        var service = new SummaryService(articles, (title,content) -> {
            if ("old".equals(title)) throw new LlmException("provider unavailable");
            return new LlmClient.LlmSummary("Done",List.of("tech"));
        },props,time);
        assertThat(service.enrichMissing().failed()).isEqualTo(1);
        assertThat(service.enrichMissing().succeeded()).isEqualTo(1);
        assertThat(service.enrichMissing().attempted()).isZero();
    }
}
