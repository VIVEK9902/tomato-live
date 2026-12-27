package com.tomato.live.support.service;

public interface AiProviderClient {

    record TokenUsage(Integer promptTokens, Integer completionTokens, Integer totalTokens) {
    }

    record ToolSelectionResult(
            boolean success,
            String toolName,
            String rawArgumentsJson,
            String errorCode,
            Integer httpStatus,
            Long retryAfterSeconds,
            long latencyMs,
            String model,
            TokenUsage usage
    ) {
        public static ToolSelectionResult selected(
                String toolName,
                String rawArgumentsJson,
                long latencyMs,
                String model,
                TokenUsage usage
        ) {
            return new ToolSelectionResult(true, toolName, rawArgumentsJson, null, 200, null, latencyMs, model, usage);
        }

        public static ToolSelectionResult failed(
                String errorCode,
                Integer httpStatus,
                Long retryAfterSeconds,
                long latencyMs,
                String model
        ) {
            return new ToolSelectionResult(false, null, null, errorCode, httpStatus, retryAfterSeconds, latencyMs, model, null);
        }
    }

    ToolSelectionResult selectTool(String customerQuestion);
}
