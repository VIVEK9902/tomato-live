package com.tomato.live.support.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;

@ConfigurationProperties(prefix = "tomato.ai")
public record AiProperties(
        boolean enabled,
        String provider,
        String baseUrl,
        String model,
        String apiKey,
        int connectTimeoutMs,
        int readTimeoutMs,
        int maxCompletionTokens,
        int maxProviderCallsPerQuestion,
        boolean fallbackEnabled,
        int maxRequestsPerMinute,
        int dailyBudget,
        int supportRequestsPerMinute,
        int circuitBreakerFailureThreshold,
        int circuitBreakerCooldownSeconds
) {
    public void validate() {
        if (connectTimeoutMs <= 0) {
            throw new IllegalStateException("AI_CONNECT_TIMEOUT_MS must be positive");
        }
        if (readTimeoutMs <= 0) {
            throw new IllegalStateException("AI_READ_TIMEOUT_MS must be positive");
        }
        if (maxCompletionTokens <= 0 || maxCompletionTokens > 4096) {
            throw new IllegalStateException("AI_MAX_COMPLETION_TOKENS must be between 1 and 4096");
        }
        if (maxProviderCallsPerQuestion < 1 || maxProviderCallsPerQuestion > 2) {
            throw new IllegalStateException("AI_MAX_PROVIDER_CALLS_PER_QUESTION must be 1 or 2");
        }
        if (maxRequestsPerMinute <= 0) {
            throw new IllegalStateException("AI_PROVIDER_MAX_REQUESTS_PER_MINUTE must be positive");
        }
        if (dailyBudget <= 0) {
            throw new IllegalStateException("AI_PROVIDER_DAILY_BUDGET must be positive");
        }
        if (supportRequestsPerMinute <= 0) {
            throw new IllegalStateException("SUPPORT_REQUESTS_PER_MINUTE must be positive");
        }
        if (circuitBreakerFailureThreshold <= 0) {
            throw new IllegalStateException("circuitBreakerFailureThreshold must be positive");
        }
        if (circuitBreakerCooldownSeconds <= 0) {
            throw new IllegalStateException("circuitBreakerCooldownSeconds must be positive");
        }
        if (baseUrl != null && !baseUrl.isBlank()) {
            URI uri = URI.create(baseUrl.trim());
            String scheme = uri.getScheme();
            if (scheme == null || (!scheme.equals("https") && !scheme.equals("http"))) {
                throw new IllegalStateException("AI_BASE_URL must use http or https");
            }
        }
    }

    public boolean hasApiKey() {
        return apiKey != null && !apiKey.isBlank();
    }

    public String normalizedChatCompletionsUrl() {
        String base = (baseUrl == null ? "" : baseUrl.trim()).replaceAll("/+$", "");
        if (base.endsWith("/chat/completions")) {
            return base;
        }
        return base + "/chat/completions";
    }
}
