package com.yumu.insightfeed.controller;

import com.yumu.insightfeed.dto.FeedSourceRequest;
import com.yumu.insightfeed.dto.FeedSourceResponse;
import com.yumu.insightfeed.dto.FetchResultResponse;
import com.yumu.insightfeed.service.FeedSourceService;
import com.yumu.insightfeed.service.RssFetchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/sources")
@Tag(name = "Feed Sources", description = "Manage RSS feed sources")
public class FeedSourceController {

    private final FeedSourceService service;
    private final RssFetchService fetchService;

    public FeedSourceController(FeedSourceService service, RssFetchService fetchService) {
        this.service = service;
        this.fetchService = fetchService;
    }

    @GetMapping
    @Operation(summary = "List all feed sources")
    public List<FeedSourceResponse> list() {
        return service.list();
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get a feed source by id")
    public FeedSourceResponse get(@PathVariable Long id) {
        return service.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a feed source")
    public FeedSourceResponse create(@Valid @RequestBody FeedSourceRequest request) {
        return service.create(request);
    }

    @PutMapping("/{id}")
    @Operation(summary = "Update a feed source")
    public FeedSourceResponse update(@PathVariable Long id,
                                     @Valid @RequestBody FeedSourceRequest request) {
        return service.update(id, request);
    }

    @PostMapping("/{id}/fetch")
    @Operation(summary = "Fetch this source now and store new articles")
    public FetchResultResponse fetch(@PathVariable Long id) {
        return fetchService.fetchSource(id);
    }

    @PostMapping("/fetch-all")
    @Operation(summary = "Fetch all enabled sources now")
    public org.springframework.http.ResponseEntity<List<FetchResultResponse>> fetchAll() {
        var run = fetchService.fetchAllEnabledRun();
        return org.springframework.http.ResponseEntity.ok()
                .header("X-InsightFeed-Remaining-Sources", Long.toString(run.remainingSources()))
                .body(run.results());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Remove unused source, or archive source with existing articles")
    public void delete(@PathVariable Long id) {
        service.delete(id);
    }
}
