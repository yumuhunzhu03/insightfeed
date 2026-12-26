package com.yumu.insightfeed.dto;

import com.yumu.insightfeed.model.Article;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

public record ArticleResponse(
        Long id,
        Long sourceId,
        String sourceName,
        String title,
        String url,
        String aiSummary,
        List<String> tags,
        LocalDateTime publishedAt,
        LocalDateTime fetchedAt
) {
    public static ArticleResponse from(Article article) {
        List<String> tags = article.getTags() == null || article.getTags().isBlank()
                ? List.of()
                : Arrays.stream(article.getTags().split(","))
                        .map(String::trim)
                        .filter(t -> !t.isEmpty())
                        .toList();
        return new ArticleResponse(
                article.getId(),
                article.getSource().getId(),
                article.getSource().getName(),
                article.getTitle(),
                article.getUrl(),
                article.getAiSummary(),
                tags,
                article.getPublishedAt(),
                article.getFetchedAt());
    }
}
