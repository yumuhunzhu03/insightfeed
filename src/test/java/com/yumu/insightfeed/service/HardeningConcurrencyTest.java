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
    @Autowired SummaryRecoveryService recovery;
    @Autowired FeedSourceService feedSources;

    @Test void expiredLastClaimIsParkedAndRequiresAuditedRecovery() {
        articles.deleteAll(); sources.deleteAll();
        var source=sources.save(new FeedSource("Retry","https://example.invalid/retry","tech"));
        var article = new Article(source,"Retry","https://example.invalid/item","last-claim");
        article.setSummaryAttempts(2);
        article = articles.save(article);
        long id = article.getId();
        var past=Instant.parse("2026-12-27T10:00:00Z");
        assertThat(articles.claimSummary(id,past,past.plusSeconds(1),3,"synthetic-claim",
                SummaryStatus.PENDING,SummaryStatus.FAILED)).isEqualTo(1);
        var now=Clock.fixed(past.plusSeconds(2),ZoneOffset.UTC);
        var calls=new AtomicInteger();
        var service=new SummaryService(articles,(title,content)->{
            calls.incrementAndGet();return new LlmClient.LlmSummary("Done",List.of("one","two","three"));
        },new LlmProperties(true,"fake","https://example.invalid","fake",1000,false,1,0,0),now);
        assertThat(service.enrichMissing().attempted()).isZero();
        assertThat(articles.findById(id).orElseThrow().getSummaryStatus()).isEqualTo(SummaryStatus.UNCERTAIN);
        assertThat(calls).hasValue(0);
        assertThatThrownBy(()->recovery.requeue(id,false)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        recovery.requeue(id,true);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM summary_recovery_event WHERE article_id=?",Integer.class,id)).isEqualTo(1);
        assertThat(service.enrichMissing().succeeded()).isEqualTo(1);
        assertThat(calls).hasValue(1);
    }

    @Test void backlogJobDrainsWithoutAnyNewFeedEntries() {
        articles.deleteAll(); sources.deleteAll();
        var source=sources.save(new FeedSource("Queue","https://example.invalid/queue","tech"));
        articles.save(new Article(source,"Old one","https://example.invalid/old1","old1"));
        articles.save(new Article(source,"Old two","https://example.invalid/old2","old2"));
        var calls=new AtomicInteger();
        var clock=Clock.systemUTC();
        var service=new SummaryService(articles,(title,content)->{
            calls.incrementAndGet(); return new LlmClient.LlmSummary("Done",List.of("one","two","three"));
        },new LlmProperties(true,"fake","https://example.invalid","fake",1000,false,1,0,0),clock);
        var job=new ScheduledSummaryJob(service);
        job.enrichBacklog(); job.enrichBacklog(); job.enrichBacklog();
        assertThat(calls).hasValue(2);
    }

    @Test void sourceRevisionAndLeasePreventChangingHistoryOrSavingStaleEntries() {
        articles.deleteAll(); sources.deleteAll();
        var source = sources.save(new FeedSource("Old name","https://example.invalid/old","tech"));
        var now = Instant.now();
        assertThat(sources.claim(source.getId(),"first",now,now.plusSeconds(60),source.getSourceVersion())).isEqualTo(1);
        assertThatThrownBy(()->feedSources.update(source.getId(),
                new com.yumu.insightfeed.dto.FeedSourceRequest("New name","https://example.invalid/new","tech",true)))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(sources.release(source.getId(),"first",now,0,source.getSourceVersion())).isEqualTo(1);
        assertThatThrownBy(()->articles.saveClaimed(new Article(source,"Stale","https://example.invalid/stale","stale"),
                sources,"first",source.getSourceVersion(),now)).hasRootCauseInstanceOf(IllegalStateException.class);
        articles.save(new Article(source,"History","https://example.invalid/history","history"));
        assertThatThrownBy(()->feedSources.update(source.getId(),
                new com.yumu.insightfeed.dto.FeedSourceRequest("New name","https://example.invalid/new","tech",true)))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }
    @Test void unknownProviderUsageRetainsReservationAndClaimCorrelation() {
        var date=LocalDate.of(2091,1,1);
        db.update("DELETE FROM llm_request_usage WHERE budget_date=?",date);
        db.update("DELETE FROM llm_daily_budget WHERE budget_date=?",date);
        var clock=Clock.fixed(date.atStartOfDay().toInstant(ZoneOffset.UTC),ZoneOffset.UTC);
        var budget=new LlmRequestBudget(db,manager,clock,1,500,1,64);
        var src=sources.save(new FeedSource("Ledger", "https://example.invalid/ledger", "test"));
        var item=articles.save(new Article(src,"Ledger", "https://example.invalid/ledger-article", "ledger-hash"));
        assertThat(articles.claimSummary(item.getId(),clock.instant(),clock.instant().plusSeconds(60),3,"fixture-claim-id",SummaryStatus.PENDING,SummaryStatus.FAILED)).isEqualTo(1);
        String id;
        try(var context=new LlmRequestContext(item.getId(),"fixture-claim-id")) { id=budget.begin(200); }
        budget.finish(id,"RESPONSE_TOO_LARGE",null,null);
        assertThat(db.queryForObject("SELECT article_id FROM llm_request_usage WHERE request_id=?",Long.class,id)).isEqualTo(item.getId());
        assertThat(db.queryForObject("SELECT claim_id FROM llm_request_usage WHERE request_id=?",String.class,id)).isEqualTo("fixture-claim-id");
        assertThat(db.queryForObject("SELECT reserved_tokens FROM llm_daily_budget WHERE budget_date=?",Long.class,date)).isEqualTo(200L);
        assertThatThrownBy(()->budget.begin(100)).isInstanceOf(LlmBudgetUnavailableException.class);
    }
    @Test void unknownProviderResultParksArticleAndRetainsReservation() throws Exception {
        articles.deleteAll(); sources.deleteAll();
        var date=LocalDate.of(2092,1,1);
        db.update("DELETE FROM llm_request_usage WHERE budget_date=?",date);
        db.update("DELETE FROM llm_daily_budget WHERE budget_date=?",date);
        var clock=Clock.fixed(date.atStartOfDay().toInstant(ZoneOffset.UTC),ZoneOffset.UTC);
        var budget=new LlmRequestBudget(db,manager,clock,10,100000,1,64);
        var src=sources.save(new FeedSource("Unknown", "https://example.invalid/unknown", "test"));
        var item=articles.save(new Article(src,"Unknown", "https://example.invalid/unknown-article", "unknown-hash"));
        var props=new LlmProperties(true,"fake","https://example.invalid","mock",1000,false,1,2,0);
        var httpClient=org.mockito.Mockito.mock(java.net.http.HttpClient.class);
        org.mockito.Mockito.when(httpClient.send(org.mockito.ArgumentMatchers.any(java.net.http.HttpRequest.class),org.mockito.ArgumentMatchers.any()))
                .thenThrow(new java.net.http.HttpTimeoutException("synthetic timeout"));
        var client=new OpenAiCompatibleLlmClient(props,new com.fasterxml.jackson.databind.ObjectMapper(),httpClient);
        org.springframework.test.util.ReflectionTestUtils.setField(client,"budget",budget);
        var service=new SummaryService(articles,client,props,clock);
        assertThat(service.enrichMissing().failed()).isEqualTo(1);
        assertThat(articles.findById(item.getId()).orElseThrow().getSummaryStatus()).isEqualTo(SummaryStatus.UNCERTAIN);
        assertThat(service.enrichMissing().attempted()).isZero();
        org.mockito.Mockito.verify(httpClient,org.mockito.Mockito.times(1)).send(org.mockito.ArgumentMatchers.any(java.net.http.HttpRequest.class),org.mockito.ArgumentMatchers.any());
        assertThat(db.queryForObject("SELECT reserved_requests FROM llm_daily_budget WHERE budget_date=?",Integer.class,date)).isEqualTo(1);
        assertThat(db.queryForObject("SELECT reserved_tokens FROM llm_daily_budget WHERE budget_date=?",Long.class,date)).isPositive();
        assertThatThrownBy(()->recovery.requeue(item.getId(),false)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        recovery.requeue(item.getId(),true);
        assertThat(db.queryForObject("SELECT reserved_requests FROM llm_daily_budget WHERE budget_date=?",Integer.class,date)).isEqualTo(1);
    }
    @Test void sourceRenameArchiveAndReenablePreserveCollectedName() {
        articles.deleteAll(); sources.deleteAll();
        var src=sources.save(new FeedSource("Old display", "https://example.invalid/rename", "test"));
        var item=articles.save(new Article(src,"Old article", "https://example.invalid/item-old", "old-name-hash"));
        var renamed=feedSources.update(src.getId(),new com.yumu.insightfeed.dto.FeedSourceRequest("New display",src.getUrl(),"test",true));
        assertThat(renamed.name()).isEqualTo("New display");
        feedSources.delete(src.getId());
        feedSources.update(src.getId(),new com.yumu.insightfeed.dto.FeedSourceRequest("New display",src.getUrl(),"test",true));
        var fresh=articles.save(new Article(sources.findById(src.getId()).orElseThrow(),"New article","https://example.invalid/item-new","new-name-hash"));
        assertThat(articles.findById(item.getId()).orElseThrow().getSourceNameAtFetch()).isEqualTo("Old display");
        assertThat(articles.findById(fresh.getId()).orElseThrow().getSourceNameAtFetch()).isEqualTo("New display");
    }
    @Test void staleClaimCannotReserveAnotherProviderCall() {
        var date=LocalDate.of(2093,1,1);
        var clock=Clock.fixed(date.atStartOfDay().toInstant(ZoneOffset.UTC),ZoneOffset.UTC);
        var budget=new LlmRequestBudget(db,manager,clock,1,1000,1,64);
        try(var context=new LlmRequestContext(Long.MAX_VALUE,"stale-fixture")) {
            assertThatThrownBy(()->budget.begin(100)).isInstanceOf(LlmOutcomeUnknownException.class);
        }
        assertThat(db.queryForObject("SELECT COUNT(*) FROM llm_daily_budget WHERE budget_date=?",Integer.class,date)).isZero();
    }
    @Test void optionalAutomaticSummaryIsDispatchedOffFetchThread() throws Exception {
        articles.deleteAll(); sources.deleteAll();
        var src=sources.save(new FeedSource("Async", "https://example.invalid/async", "test"));
        var started=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var props=new LlmProperties(true,"synthetic","https://example.invalid","mock",1000,true,1,0,0);
        var summary=new SummaryService(articles,(title,content)->{
            started.countDown();
            try { if(!release.await(5,TimeUnit.SECONDS)) throw new IllegalStateException("fixture timeout"); }
            catch(InterruptedException e){ Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            return new LlmClient.LlmSummary("Synthetic",List.of("one","two","three"));
        },props,Clock.systemUTC());
        var dispatcher=new SummaryAutoEnrichmentDispatcher(summary);
        try {
            String xml="<rss version='2.0'><channel><title>Fixture</title><link>https://example.invalid/</link><description>d</description><item><title>Item</title><link>https://example.invalid/async-item</link></item></channel></rss>";
            var service=new RssFetchService(sources,articles,url -> new java.io.ByteArrayInputStream(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8)),dispatcher,Clock.systemUTC());
            // By the time the provider is released, the synchronous fetch has already returned.
            assertThat(service.fetchSource(src.getId()).newCount()).isEqualTo(1);
            assertThat(started.await(2,TimeUnit.SECONDS)).isTrue();
            assertThat(articles.findAll().getFirst().getAiSummary()).isNull();
            release.countDown();
            long cutoff=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
            while(articles.findAll().getFirst().getAiSummary()==null && System.nanoTime()<cutoff) Thread.sleep(10);
            assertThat(articles.findAll().getFirst().getAiSummary()).isEqualTo("Synthetic");
        } finally { release.countDown(); dispatcher.close(); }
    }
}
