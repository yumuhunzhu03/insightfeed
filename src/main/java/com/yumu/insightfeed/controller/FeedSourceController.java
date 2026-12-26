package com.yumu.insightfeed.controller;

import com.yumu.insightfeed.dto.FeedSourceRequest;
import com.yumu.insightfeed.dto.FeedSourceResponse;
import com.yumu.insightfeed.service.FeedSourceService;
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

    public FeedSourceController(FeedSourceService service) {
        this.service = service;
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

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Delete a feed source")
    public void delete(@PathVariable Long id) {
        service.delete(id);
    }
}
