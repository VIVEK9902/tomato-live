package com.tomato.live.support.service;

import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.auth.model.AuthenticatedActor;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.order.model.Order;
import com.tomato.live.order.repository.OrderRepository;
import com.tomato.live.support.config.AiProperties;
import com.tomato.live.support.dto.SupportRequest;
import com.tomato.live.support.dto.SupportResponse;
import com.tomato.live.support.model.SupportMode;
import com.tomato.live.support.service.AiProviderClient.ToolSelectionResult;
import com.tomato.live.support.service.AiQuotaAndRateLimiter.RateLimitResult;
import com.tomato.live.support.service.OrderSupportSnapshotService.SupportSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class SupportService {

    public record SupportResult(SupportResponse response, Long retryAfterSeconds) {
    }

    private static final Logger log = LoggerFactory.getLogger(SupportService.class);

    private final OrderRepository orderRepository;
    private final OrderSupportSnapshotService snapshotService;
    private final AiProviderClient aiProviderClient;
    private final SupportToolExecutor toolExecutor;
    private final GroundedAnswerService answerService;
    private final AiQuotaAndRateLimiter quotaAndRateLimiter;
    private final AiProperties aiProperties;
    private final Clock clock;

    public SupportService(
            OrderRepository orderRepository,
            OrderSupportSnapshotService snapshotService,
            AiProviderClient aiProviderClient,
            SupportToolExecutor toolExecutor,
            GroundedAnswerService answerService,
            AiQuotaAndRateLimiter quotaAndRateLimiter,
            AiProperties aiProperties,
            Clock clock
    ) {
        this.orderRepository = orderRepository;
        this.snapshotService = snapshotService;
        this.aiProviderClient = aiProviderClient;
        this.toolExecutor = toolExecutor;
        this.answerService = answerService;
        this.quotaAndRateLimiter = quotaAndRateLimiter;
        this.aiProperties = aiProperties;
        this.clock = clock;
    }

    public SupportResult ask(AuthenticatedActor actor, SupportRequest request) {
        // 1. Strict role + order UUID + ownership check BEFORE spending any rate-limit or AI quota.
        if (actor.role() != ActorRole.CUSTOMER) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only CUSTOMER actors can use order support");
        }
        UUID orderId = parseUuid(request.order_id());
        Order authOrder = orderRepository.findById(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));
        if (!authOrder.customerId().equals(actor.id())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found");
        }

        // 2. Per-customer rate limit (429 + Retry-After).
        RateLimitResult customerLimit = quotaAndRateLimiter.checkCustomerRateLimit(actor.id());
        if (!customerLimit.allowed()) {
            throw new RateLimitedException(customerLimit.retryAfterSeconds());
        }

        String question = request.question().trim();
        SupportMode mode = SupportMode.FALLBACK;
        String selectedTool = null;

        // 3. Try native Groq tool selection when enabled, configured, and within budget/circuit breaker.
        //    No DB transaction or row lock is held during the external HTTP call.
        if (aiProperties.enabled() && aiProperties.hasApiKey() && quotaAndRateLimiter.tryConsumeProviderBudget()) {
            ToolSelectionResult aiResult = aiProviderClient.selectTool(question);
            if (aiResult.success() && toolExecutor.isValidToolCall(aiResult.toolName(), aiResult.rawArgumentsJson(), orderId)) {
                quotaAndRateLimiter.recordProviderSuccess();
                mode = SupportMode.AI;
                selectedTool = aiResult.toolName();
                log.info(
                        "Support AI tool selected: model={} tool={} latency_ms={} total_tokens={}",
                        aiResult.model(),
                        selectedTool,
                        aiResult.latencyMs(),
                        aiResult.usage() == null ? null : aiResult.usage().totalTokens()
                );
            } else {
                if (!aiResult.success()) {
                    quotaAndRateLimiter.recordProviderFailure(aiResult.httpStatus(), aiResult.retryAfterSeconds());
                    log.info("Support AI fallback triggered: error_code={} latency_ms={}",
                            aiResult.errorCode(), aiResult.latencyMs());
                } else {
                    quotaAndRateLimiter.recordProviderFailure(null, null);
                    log.info("Support AI fallback triggered: invalid_tool_or_args");
                }
                if (!aiProperties.fallbackEnabled()) {
                    throw new ApiException(
                            HttpStatus.SERVICE_UNAVAILABLE,
                            "AI_SUPPORT_UNAVAILABLE",
                            "AI support is temporarily unavailable"
                    );
                }
            }
        } else if (!aiProperties.fallbackEnabled()) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AI_SUPPORT_UNAVAILABLE",
                    "AI support is temporarily unavailable"
            );
        }

        if (selectedTool == null) {
            selectedTool = selectFallbackTool(question);
        }

        // 4. Re-read fresh authoritative order + dispatch evidence + Redis presence + ETA after any AI call.
        SupportSnapshot fresh = snapshotService.capture(orderId);
        // Execute allowlisted read-only tool to materialize grounded evidence.
        toolExecutor.execute(selectedTool, fresh);
        String answer = answerService.render(selectedTool, fresh);

        SupportResponse response = new SupportResponse(
                fresh.order().id().toString(),
                question,
                answer,
                fresh.order().status().name(),
                fresh.eta().etaSeconds(),
                fresh.eta().etaAvailable(),
                fresh.eta().unavailableReason(),
                fresh.delay().reason().name(),
                fresh.delay().isDelayed(),
                mode.name(),
                List.of(selectedTool),
                clock.instant()
        );
        return new SupportResult(response, null);
    }

    public String selectFallbackTool(String question) {
        String q = question.toLowerCase(Locale.ROOT);
        if (q.contains("late") || q.contains("delay") || q.contains("why") || q.contains("slow") || q.contains("waiting")) {
            return SupportToolRegistry.TOOL_CLASSIFY_DELAY;
        }
        if (q.contains("eta") || q.contains("when") || q.contains("arrive") || q.contains("long") || q.contains("minute")) {
            return SupportToolRegistry.TOOL_GET_DELIVERY_ETA;
        }
        return SupportToolRegistry.TOOL_GET_ORDER_STATUS;
    }

    private UUID parseUuid(String raw) {
        try {
            return UUID.fromString(raw.trim());
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "order_id must be a valid UUID");
        }
    }

    public static final class RateLimitedException extends RuntimeException {
        private final long retryAfterSeconds;

        public RateLimitedException(long retryAfterSeconds) {
            super("Too many support requests");
            this.retryAfterSeconds = Math.max(1L, retryAfterSeconds);
        }

        public long retryAfterSeconds() {
            return retryAfterSeconds;
        }
    }
}
