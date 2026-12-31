package com.yumu.insightfeed.model;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import org.hibernate.annotations.BatchSize;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * A single article fetched from a {@link FeedSource}.
 *
 * <p>Deduplication relies on two unique constraints: the article {@code url}
 * and a {@code contentHash} (e.g. SHA-256 of normalized title + url), so the
 * same story arriving from different feeds is stored only once.
 *
 * <p>{@code aiSummary} and {@code tags} are filled in by the LLM
 * summarization step and are therefore empty until enrichment succeeds.
 * Tags live in the {@code article_tag} collection table (Flyway V3) so
 * tag filtering is an exact indexed equality. The {@code summary*}
 * columns (Flyway V4) record enrichment observability: lifecycle
 * status, attempt count, last sanitized error, model, prompt version,
 * provider token usage and when the summary was stored.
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

    @jakarta.persistence.Version
    @Column(name = "row_version", nullable = false)
    private long rowVersion;

    @Column(name = "summary_claim_until")
    private Instant summaryClaimUntil;

    @Column(name = "summary_claim_id", length = 36)
    private String summaryClaimId;
    public String getSummaryClaimId() { return summaryClaimId; }

    @Column(name = "summary_next_retry_at")
    private Instant summaryNextRetryAt;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "source_id", nullable = false)
    private FeedSource source;

    @Column(nullable = false, length = 512)
    private String title;

    // MySQL V7 enforces URL uniqueness with generated SHA-256; H2 V1 uses a full unique index.
    @Column(nullable = false, length = 1024)
    private String url;

    @Column(name = "url_sha256", columnDefinition = "BINARY(32)", insertable = false, updatable = false)
    private byte[] urlSha256;

    @Column(name = "canonical_url_sha256", columnDefinition = "BINARY(32)", nullable = false)
    private byte[] canonicalUrlSha256;

    @Column(name = "source_name_at_fetch", nullable = false, updatable = false, length = 100)
    private String sourceNameAtFetch;

    public String getSourceNameAtFetch() {
        return sourceNameAtFetch == null ? source.getName() : sourceNameAtFetch;
    }

    @Column(columnDefinition = "TEXT")
    private String content;

    @Column(columnDefinition = "TEXT")
    private String aiSummary;

    /** Normalized lowercase tags, e.g. {"ai", "llm", "agents"}. */
    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(name = "article_tag",
            joinColumns = @JoinColumn(name = "article_id"),
            indexes = @Index(name = "idx_article_tag_tag", columnList = "tag"))
    @Column(name = "tag", nullable = false, length = 128)
    @BatchSize(size = 50)
    private Set<String> tags = new LinkedHashSet<>();

    @Enumerated(EnumType.STRING)
    @Column(name = "summary_status", nullable = false, length = 16)
    private SummaryStatus summaryStatus = SummaryStatus.PENDING;

    /** Enrichment calls made for this article (HTTP retries excluded). */
    @Column(name = "summary_attempts", nullable = false)
    private int summaryAttempts;

    /** Sanitized, capped last failure; never contains the API key. */
    @Column(name = "summary_last_error", length = 512)
    private String summaryLastError;

    @Column(name = "summary_model", length = 128)
    private String summaryModel;

    @Column(name = "summary_prompt_version", length = 32)
    private String summaryPromptVersion;

    @Column(name = "prompt_tokens")
    private Integer promptTokens;

    @Column(name = "completion_tokens")
    private Integer completionTokens;

    @Column(name = "summarized_at")
    private Instant summarizedAt;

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
        canonicalUrlSha256 = CanonicalArticleUrl.digest(url);
        sourceNameAtFetch = source.getName();
        // The fetch service sets fetchedAt from its injected Clock; this
        // is only a fallback for articles created any other way.
        if (this.fetchedAt == null) {
            this.fetchedAt = Instant.now();
        }
    }

    public Instant getSummaryClaimUntil() { return summaryClaimUntil; }
    public void setSummaryClaimUntil(Instant value) { summaryClaimUntil = value; }
    public Instant getSummaryNextRetryAt() { return summaryNextRetryAt; }
    public void setSummaryNextRetryAt(Instant value) { summaryNextRetryAt = value; }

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
        this.canonicalUrlSha256 = CanonicalArticleUrl.digest(url);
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

    public Set<String> getTags() {
        return tags;
    }

    public void setTags(Set<String> tags) {
        this.tags = tags == null ? new LinkedHashSet<>() : new LinkedHashSet<>(tags);
    }

    public SummaryStatus getSummaryStatus() {
        return summaryStatus;
    }

    public void setSummaryStatus(SummaryStatus summaryStatus) {
        this.summaryStatus = summaryStatus;
    }

    public int getSummaryAttempts() {
        return summaryAttempts;
    }

    public void setSummaryAttempts(int summaryAttempts) {
        this.summaryAttempts = summaryAttempts;
    }

    public String getSummaryLastError() {
        return summaryLastError;
    }

    public void setSummaryLastError(String summaryLastError) {
        this.summaryLastError = summaryLastError;
    }

    public String getSummaryModel() {
        return summaryModel;
    }

    public void setSummaryModel(String summaryModel) {
        this.summaryModel = summaryModel;
    }

    public String getSummaryPromptVersion() {
        return summaryPromptVersion;
    }

    public void setSummaryPromptVersion(String summaryPromptVersion) {
        this.summaryPromptVersion = summaryPromptVersion;
    }

    public Integer getPromptTokens() {
        return promptTokens;
    }

    public void setPromptTokens(Integer promptTokens) {
        this.promptTokens = promptTokens;
    }

    public Integer getCompletionTokens() {
        return completionTokens;
    }

    public void setCompletionTokens(Integer completionTokens) {
        this.completionTokens = completionTokens;
    }

    public Instant getSummarizedAt() {
        return summarizedAt;
    }

    public void setSummarizedAt(Instant summarizedAt) {
        this.summarizedAt = summarizedAt;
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
