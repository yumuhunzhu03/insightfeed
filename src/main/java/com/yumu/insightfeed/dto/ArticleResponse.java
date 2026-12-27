package com.yumu.insightfeed.dto;

import com.yumu.insightfeed.model.Article;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

/**
 * Article as exposed by the API.
 *
 * <p>{@code excerpt} is a truncated plain-text preview of the article
 * content, so list views (including the web page) can show something
 * meaningful before the LLM summary exists, without shipping the full
 * article body in every response.
 */
public record ArticleResponse(
        Long id,
        Long sourceId,
        String sourceName,
        String title,
        String url,
        String aiSummary,
        String excerpt,
        List<String> tags,
        LocalDateTime publishedAt,
        LocalDateTime fetchedAt
) {
    static final int EXCERPT_MAX_LENGTH = 280;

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
                excerptOf(article.getContent()),
                tags,
                article.getPublishedAt(),
                article.getFetchedAt());
    }

    /** Collapse whitespace and truncate on a word boundary. Null-safe. */
    static String excerptOf(String content) {
        if (content == null || content.isBlank()) {
            return null;
        }
        String normalized = content.replaceAll("\\s+", " ").trim();
        if (normalized.length() <= EXCERPT_MAX_LENGTH) {
            return normalized;
        }
        String cut = normalized.substring(0, EXCERPT_MAX_LENGTH);
        int lastSpace = cut.lastIndexOf(' ');
        if (lastSpace > EXCERPT_MAX_LENGTH / 2) {
            cut = cut.substring(0, lastSpace);
        }
        return cut + "…";
    }
}
