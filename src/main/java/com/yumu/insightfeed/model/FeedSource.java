package com.yumu.insightfeed.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * An RSS feed source that InsightFeed polls for new articles.
 */
@Entity
@Table(name = "feed_source")
public class FeedSource {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @jakarta.persistence.Version
    @Column(name = "source_version", nullable = false)
    private long sourceVersion;
    @Column(name = "fetch_claim_token", insertable = false, updatable = false)
    private String fetchClaimToken;
    @Column(name = "fetch_claim_until", insertable = false, updatable = false)
    private java.time.Instant fetchClaimUntil;
    public java.time.Instant getFetchClaimUntil() { return fetchClaimUntil; }
    @Column(name = "fetch_cursor", insertable = false, updatable = false)
    private long fetchCursor;
    public long getSourceVersion() { return sourceVersion; }
    public String getFetchClaimToken() { return fetchClaimToken; }
    public long getFetchCursor() { return fetchCursor; }

    @Column(nullable = false, length = 100)
    private String name;

    @Column(nullable = false, unique = true, length = 512)
    private String url;

    @Column(length = 50)
    private String category;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(nullable = false)
    private LocalDateTime updatedAt;

    public FeedSource() {
    }

    public FeedSource(String name, String url, String category) {
        this.name = name;
        this.url = url;
        this.category = category;
    }

    @PrePersist
    void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = LocalDateTime.now();
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getCategory() {
        return category;
    }

    public void setCategory(String category) {
        this.category = category;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }
}
