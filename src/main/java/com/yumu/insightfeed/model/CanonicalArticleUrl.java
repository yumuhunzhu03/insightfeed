package com.yumu.insightfeed.model;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Stable V11 article identity (do not change this historical algorithm; add a new migration for a future identity change): only scheme/host case is folded. Preserve path/query/fragment bytes. */
public final class CanonicalArticleUrl {
    private CanonicalArticleUrl() {}
    public static String canonical(String url) {
        URI uri = URI.create(url.trim());
        String scheme = uri.getScheme();
        if (scheme == null || !("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))
                || uri.getHost() == null || uri.getUserInfo() != null)
            throw new IllegalArgumentException("Article URL is not a supported HTTP(S) identity");
        return scheme.toLowerCase(Locale.ROOT) + "://" + uri.getHost().toLowerCase(Locale.ROOT)
                + (uri.getPort() == -1 ? "" : ":" + uri.getPort())
                + (uri.getRawPath() == null ? "" : uri.getRawPath())
                + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery())
                + (uri.getRawFragment() == null ? "" : "#" + uri.getRawFragment());
    }
    public static byte[] digest(String url) {
        try { return MessageDigest.getInstance("SHA-256").digest(canonical(url).getBytes(StandardCharsets.UTF_8)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
