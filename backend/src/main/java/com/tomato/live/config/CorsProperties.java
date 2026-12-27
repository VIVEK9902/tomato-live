package com.tomato.live.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/**
 * Exact comma-separated CORS origins permitted to call the API from browsers.
 * Wildcards, credentials, paths, queries, fragments, and non-HTTP(S) schemes are rejected.
 */
@ConfigurationProperties(prefix = "tomato.cors")
public record CorsProperties(String allowedOrigins) {

    public List<String> parsedAllowedOrigins() {
        if (allowedOrigins == null || allowedOrigins.isBlank()) {
            return List.of();
        }
        List<String> origins = new ArrayList<>();
        for (String raw : allowedOrigins.split(",")) {
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.contains("*")) {
                throw new IllegalArgumentException("Wildcard CORS origins are not allowed: " + trimmed);
            }
            URI uri;
            try {
                uri = URI.create(trimmed);
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("Invalid CORS origin URI: " + trimmed, ex);
            }
            String scheme = uri.getScheme();
            if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
                throw new IllegalArgumentException("CORS origin must use http or https: " + trimmed);
            }
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                throw new IllegalArgumentException("CORS origin must include a host: " + trimmed);
            }
            if (uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null
                    || (uri.getRawPath() != null && !uri.getRawPath().isEmpty())) {
                throw new IllegalArgumentException(
                        "CORS origin must be an exact scheme://host[:port] with no path, query, fragment, or userinfo: " + trimmed
                );
            }
            origins.add(trimmed);
        }
        return List.copyOf(origins);
    }
}
