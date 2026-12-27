package com.yumu.insightfeed.controller;

import com.yumu.insightfeed.dto.DailyDigestResponse;
import com.yumu.insightfeed.service.DigestService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@RestController
@RequestMapping("/api/digest")
@Tag(name = "Digest", description = "Daily digest of fetched articles")
public class DigestController {

    private final DigestService service;

    public DigestController(DigestService service) {
        this.service = service;
    }

    @GetMapping("/daily")
    @Operation(summary = "Daily digest: top articles (AI-summarized first, "
            + "then newest), tag frequencies and per-source counts for one "
            + "day in the configured digest timezone (default: today). "
            + "An empty day returns zero counts, not 404.")
    public DailyDigestResponse daily(
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) Integer limit) {
        return service.dailyDigest(date, limit);
    }
}
