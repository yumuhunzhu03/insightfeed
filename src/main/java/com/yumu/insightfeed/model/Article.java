package com.yumu.insightfeed.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * A single article fetched from a {@link FeedSource}.
 *
 * <p>Deduplication relies on two unique constraints: the article {@code url}
 * and a {@code contentHash} (e.g. SHA-256 of normalized title + url), so the
 * same story arriving from different feeds is stored only once.
 *
 * <p>{@code aiSummary} and {@code tags} are filled in asynchronously by the
 * LLM summarization step and are therefore nullable. Tags are stored as a
 * comma-separated string for MVP simplicity.
 *
 * <p>{@code publishedAt}/{@code fetchedAt} are {@link Instant}s: absolute
 * points in time, stored and exposed in UTC (ISO-8601 with {@code Z}).
 * Timezones only enter at the edges (RSS parsing, digest day boundaries,
 * UI rendering), never in storage.
 */
@Entity
@Table(name = "article")
public class Article {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "source_id", nullable = false)
    private FeedSource source;

    @Column(nullable = false, length = 512)
    private String title;

    @Column(nullable = false, unique = true, length = 1024)
    private String url;

    @Column(columnDefinition = "TEXT")
    private String content;

    @Column(columnDefinition = "TEXT")
    private String aiSummary;

    /** Comma-separated tags, e.g. "ai,llm,agents". Nullable until summarized. */
    @Column(length = 512)
    private String tags;

    @Column(nullable = false, unique = true, length = 64)
    private String contentHash;

    private Instant publishedAt;

    @Column(nullable = false, updatable = false)
    private Instant fetchedAt;

    public Article() {
    }

    public Article(FeedSource source, String title, String url, String contentHash) {
        this.source = source;
        this.title = title;
        this.url = url;
        this.contentHash = contentHash;
    }

    @PrePersist
    void onCreate() {
        // The fetch service sets fetchedAt from its injected Clock; this
        // is only a fallback for articles created any other way.
        if (this.fetchedAt == null) {
            this.fetchedAt = Instant.now();
        }
    }

    public Long getId() {
        return id;
    }

    public FeedSource getSource() {
        return source;
    }

    public void setSource(FeedSource source) {
        this.source = source;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public String getAiSummary() {
        return aiSummary;
    }

    public void setAiSummary(String aiSummary) {
        this.aiSummary = aiSummary;
    }

    public String getTags() {
        return tags;
    }

    public void setTags(String tags) {
        this.tags = tags;
    }

    public String getContentHash() {
        return contentHash;
    }

    public void setContentHash(String contentHash) {
        this.contentHash = contentHash;
    }

    public Instant getPublishedAt() {
        return publishedAt;
    }

    public void setPublishedAt(Instant publishedAt) {
        this.publishedAt = publishedAt;
    }

    public Instant getFetchedAt() {
        return fetchedAt;
    }

    public void setFetchedAt(Instant fetchedAt) {
        this.fetchedAt = fetchedAt;
    }
}
