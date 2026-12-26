package com.yumu.insightfeed.controller;

import com.yumu.insightfeed.dto.ArticleResponse;
import com.yumu.insightfeed.service.ArticleService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/articles")
@Tag(name = "Articles", description = "Browse fetched articles")
public class ArticleController {

    private final ArticleService service;

    public ArticleController(ArticleService service) {
        this.service = service;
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

    @GetMapping("/{id}")
    @Operation(summary = "Get an article by id")
    public ArticleResponse get(@PathVariable Long id) {
        return service.get(id);
    }
}
