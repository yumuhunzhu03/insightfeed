package com.yumu.insightfeed.controller;

import com.yumu.insightfeed.dto.ArticleResponse;
import com.yumu.insightfeed.dto.EnrichmentStatsResponse;
import com.yumu.insightfeed.dto.EnrichResultResponse;
import com.yumu.insightfeed.service.ArticleService;
import com.yumu.insightfeed.service.SummaryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/articles")
@Tag(name = "Articles", description = "Browse fetched articles")
public class ArticleController {

    private final ArticleService service;
    private final SummaryService summaryService;
    private final com.yumu.insightfeed.service.LlmRequestBudget budget;

    private final com.yumu.insightfeed.service.SummaryRecoveryService recovery;

    public ArticleController(ArticleService service, SummaryService summaryService,
            com.yumu.insightfeed.service.LlmRequestBudget budget,
            com.yumu.insightfeed.service.SummaryRecoveryService recovery) {
        this.recovery = recovery;
        this.service = service;
        this.summaryService = summaryService;
        this.budget = budget;
    }

    @GetMapping
    @Operation(summary = "List articles (paged), optionally filtered by keyword and/or tag")
    public Page<ArticleResponse> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String tag,
            @PageableDefault(size = 20, sort = "publishedAt", direction = Sort.Direction.DESC)
            Pageable pageable) {
        return service.search(keyword, tag, pageable);
    }

    @GetMapping("/enrichment-stats")
    @Operation(summary = "Aggregate LLM enrichment stats: counts by status, "
            + "attempt/token totals, last summarized time (no per-article errors)")
    public EnrichmentStatsResponse enrichmentStats() {
        return summaryService.enrichmentStats();
    }

    @GetMapping("/request-usage")
    public java.util.Map<String,Object> requestUsage() { return budget.today(); }

    @GetMapping("/summary-recovery")
    public java.util.List<java.util.Map<String,Object>> blockedSummaries(@RequestParam(defaultValue = "0") long afterId) { return recovery.blocked(afterId); }

    public record RecoveryRequest(boolean acknowledgePotentialDuplicateCharge) {}

    @PostMapping("/{id}/summary-recovery")
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void recover(@PathVariable Long id, @org.springframework.web.bind.annotation.RequestBody RecoveryRequest request) {
        recovery.requeue(id, request.acknowledgePotentialDuplicateCharge());
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get an article by id")
    public ArticleResponse get(@PathVariable Long id) {
        return service.get(id);
    }

    @PostMapping("/enrich")
    @Operation(summary = "Generate LLM summaries+tags for articles missing them "
            + "(batch-limited; no-op reporting disabled=true without an API key)")
    public EnrichResultResponse enrichMissing() {
        return summaryService.enrichMissing();
    }

    @PostMapping("/{id}/enrich")
    @Operation(summary = "Generate the LLM summary+tags for one article "
            + "(unchanged if already summarized or LLM is disabled)")
    public ArticleResponse enrich(@PathVariable Long id) {
        return ArticleResponse.from(summaryService.enrichById(id));
    }
}
