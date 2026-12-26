package com.yumu.insightfeed.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.hibernate.validator.constraints.URL;

/**
 * Payload for creating or updating a feed source.
 */
public record FeedSourceRequest(
        @NotBlank(message = "name is required")
        @Size(max = 100, message = "name must be at most 100 characters")
        String name,

        @NotBlank(message = "url is required")
        @URL(message = "url must be a valid URL")
        @Size(max = 512, message = "url must be at most 512 characters")
        String url,

        @Size(max = 50, message = "category must be at most 50 characters")
        String category,

        Boolean enabled
) {
    public boolean enabledOrDefault() {
        return enabled == null || enabled;
    }
}
