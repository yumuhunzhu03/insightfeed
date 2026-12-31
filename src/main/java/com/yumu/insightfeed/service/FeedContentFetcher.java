package com.yumu.insightfeed.service;

import java.io.IOException;
import java.io.InputStream;

/**
 * Fetches the raw XML of an RSS feed.
 *
 * <p>Kept as a small interface so the HTTP layer can be replaced with a
 * stub in tests — the fetching/parsing logic in {@link RssFetchService}
 * then runs fully offline against a sample feed.
 */
@FunctionalInterface
public interface FeedContentFetcher {

    /**
     * Downloads the feed at {@code url} and returns its content.
     * The caller is responsible for closing the returned stream.
     *
     * @throws IOException if the feed cannot be downloaded
     */
    InputStream fetch(String url) throws IOException;

    /** Production transport bounds its own deadline by the enclosing fetch run. */
    default InputStream fetch(String url, long runDeadlineNanos) throws IOException { return fetch(url); }
}
