package com.yumu.insightfeed.dto;

import com.yumu.insightfeed.model.FeedSource;

import java.time.LocalDateTime;

public record FeedSourceResponse(
        Long id,
        String name,
        String url,
        String category,
        boolean enabled,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
    public static FeedSourceResponse from(FeedSource source) {
        return new FeedSourceResponse(
                source.getId(),
                source.getName(),
                source.getUrl(),
                source.getCategory(),
                source.isEnabled(),
                source.getCreatedAt(),
                source.getUpdatedAt());
    }
}
