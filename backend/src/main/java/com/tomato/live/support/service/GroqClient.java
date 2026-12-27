package com.tomato.live.support.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.support.config.AiProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpTimeoutException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI-compatible Groq Chat Completions client using Spring RestClient.
 * Never logs Authorization headers, API keys, system prompts, or raw payloads.
 */
@Component
public class GroqClient implements AiProviderClient {

    private static final Logger log = LoggerFactory.getLogger(GroqClient.class);

    private final RestClient restClient;
    private final AiProperties properties;
    private final SupportToolRegistry toolRegistry;
    private final ObjectMapper objectMapper;

    public GroqClient(
            @Qualifier("aiProviderRestClient") RestClient restClient,
            AiProperties properties,
            SupportToolRegistry toolRegistry,
            ObjectMapper objectMapper
    ) {
        this.restClient = restClient;
        this.properties = properties;
        this.toolRegistry = toolRegistry;
        this.objectMapper = objectMapper;
    }

    @Override
    public ToolSelectionResult selectTool(String customerQuestion) {
        String url = properties.normalizedChatCompletionsUrl();
        String model = properties.model();
        long startNs = System.nanoTime();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", List.of(
                Map.of("role", "system", "content", SupportToolRegistry.SYSTEM_PROMPT),
                Map.of("role", "user", "content", customerQuestion)
        ));
        body.put("tools", toolRegistry.toolDefinitions());
        body.put("tool_choice", "required");
        body.put("reasoning_effort", "low");
        body.put("max_completion_tokens", properties.maxCompletionTokens());
        body.put("stream", false);

        try {
            ResponseEntity<String> response = restClient.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("Authorization", "Bearer " + properties.apiKey())
                    .body(body)
                    .retrieve()
                    .toEntity(String.class);

            long latencyMs = elapsedMs(startNs);
            return parseResponse(response.getBody(), latencyMs, model);
        } catch (RestClientResponseException ex) {
            long latencyMs = elapsedMs(startNs);
            int status = ex.getStatusCode().value();
            Long retryAfter = parseRetryAfterSeconds(ex.getResponseHeaders() == null
                    ? null : ex.getResponseHeaders().getFirst("Retry-After"));
            String code = switch (status) {
                case 429 -> "PROVIDER_RATE_LIMITED";
                case 401 -> "PROVIDER_AUTH_FAILED";
                case 403 -> "PROVIDER_FORBIDDEN";
                default -> status >= 500 ? "PROVIDER_SERVER_ERROR" : "PROVIDER_HTTP_ERROR";
            };
            log.warn("Groq tool call failed: status={} code={} latency_ms={}", status, code, latencyMs);
            return ToolSelectionResult.failed(code, status, retryAfter, latencyMs, model);
        } catch (ResourceAccessException ex) {
            long latencyMs = elapsedMs(startNs);
            boolean timeout = ex.getCause() instanceof HttpTimeoutException
                    || (ex.getMessage() != null && ex.getMessage().toLowerCase().contains("timed out"));
            String code = timeout ? "PROVIDER_TIMEOUT" : "PROVIDER_UNAVAILABLE";
            log.warn("Groq tool call failed: code={} latency_ms={}", code, latencyMs);
            return ToolSelectionResult.failed(code, null, null, latencyMs, model);
        } catch (Exception ex) {
            long latencyMs = elapsedMs(startNs);
            log.warn("Groq tool call failed: error={} latency_ms={}", ex.getClass().getSimpleName(), latencyMs);
            return ToolSelectionResult.failed("PROVIDER_ERROR", null, null, latencyMs, model);
        }
    }

    private ToolSelectionResult parseResponse(String rawJson, long latencyMs, String configuredModel) {
        if (rawJson == null || rawJson.isBlank()) {
            return ToolSelectionResult.failed("EMPTY_RESPONSE", 200, null, latencyMs, configuredModel);
        }
        try {
            JsonNode root = objectMapper.readTree(rawJson);
            String model = root.path("model").asText(configuredModel);
            TokenUsage usage = extractUsage(root.path("usage"));

            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.isEmpty()) {
                return ToolSelectionResult.failed("EMPTY_CHOICES", 200, null, latencyMs, model);
            }
            JsonNode toolCalls = choices.get(0).path("message").path("tool_calls");
            if (!toolCalls.isArray() || toolCalls.isEmpty()) {
                return ToolSelectionResult.failed("NO_TOOL_CALL", 200, null, latencyMs, model);
            }
            JsonNode function = toolCalls.get(0).path("function");
            String name = function.path("name").asText(null);
            JsonNode argsNode = function.get("arguments");
            if (name == null || name.isBlank()) {
                return ToolSelectionResult.failed("MALFORMED_TOOL_CALL", 200, null, latencyMs, model);
            }
            String argsJson;
            if (argsNode == null || argsNode.isNull()) {
                argsJson = "{}";
            } else if (argsNode.isTextual()) {
                argsJson = argsNode.asText();
            } else if (argsNode.isObject()) {
                argsJson = objectMapper.writeValueAsString(argsNode);
            } else {
                return ToolSelectionResult.failed("MALFORMED_TOOL_ARGS", 200, null, latencyMs, model);
            }
            return ToolSelectionResult.selected(name, argsJson, latencyMs, model, usage);
        } catch (Exception ex) {
            return ToolSelectionResult.failed("MALFORMED_RESPONSE", 200, null, latencyMs, configuredModel);
        }
    }

    private TokenUsage extractUsage(JsonNode usageNode) {
        if (usageNode == null || usageNode.isMissingNode() || !usageNode.isObject()) {
            return null;
        }
        Integer prompt = usageNode.hasNonNull("prompt_tokens") ? usageNode.get("prompt_tokens").asInt() : null;
        Integer completion = usageNode.hasNonNull("completion_tokens") ? usageNode.get("completion_tokens").asInt() : null;
        Integer total = usageNode.hasNonNull("total_tokens") ? usageNode.get("total_tokens").asInt() : null;
        return new TokenUsage(prompt, completion, total);
    }

    private static Long parseRetryAfterSeconds(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        try {
            long val = Long.parseLong(header.trim());
            return val > 0 ? val : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static long elapsedMs(long startNs) {
        return Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
    }
}
