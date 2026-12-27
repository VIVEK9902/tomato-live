package com.tomato.live.support.service;

import com.tomato.live.support.config.AiProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Redis-backed fixed-window customer rate limiter, provider request budget guard,
 * and in-process provider circuit breaker / cooldown.
 *
 * Keys:
 * - tomato:support:rl:{customerId}   per-customer requests/minute (60s TTL)
 * - tomato:ai:rl:minute              global provider requests/minute (60s TTL)
 * - tomato:ai:rl:day:{yyyyMMdd}      global UTC daily budget (86400s TTL; resets at 00:00 UTC)
 */
@Component
public class AiQuotaAndRateLimiter {

    public record RateLimitResult(boolean allowed, long retryAfterSeconds) {
    }

    private static final Logger log = LoggerFactory.getLogger(AiQuotaAndRateLimiter.class);
    private static final DateTimeFormatter DAY_FMT = DateTimeFormatter.BASIC_ISO_DATE;
    private static final long MIN_COOLDOWN_MS = 5_000L;
    private static final long MAX_COOLDOWN_MS = 300_000L;

    private final StringRedisTemplate redisTemplate;
    private final AiProperties properties;
    private final Clock clock;
    private final DefaultRedisScript<List> windowScript;

    private final AtomicInteger consecutiveFailures = new AtomicInteger(0);
    private final AtomicLong cooldownUntilMs = new AtomicLong(0L);

    @SuppressWarnings("rawtypes")
    public AiQuotaAndRateLimiter(StringRedisTemplate redisTemplate, AiProperties properties, Clock clock) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
        this.clock = clock;
        this.windowScript = new DefaultRedisScript<>();
        this.windowScript.setLocation(new ClassPathResource("redis/rate_limit_window.lua"));
        this.windowScript.setResultType(List.class);
    }

    public RateLimitResult checkCustomerRateLimit(UUID customerId) {
        return checkWindow("tomato:support:rl:" + customerId, 60L, properties.supportRequestsPerMinute(), true);
    }

    public boolean tryConsumeProviderBudget() {
        long nowMs = clock.millis();
        if (nowMs < cooldownUntilMs.get()) {
            return false;
        }
        RateLimitResult minute = checkWindow("tomato:ai:rl:minute", 60L, properties.maxRequestsPerMinute(), false);
        if (!minute.allowed()) {
            return false;
        }
        String dayKey = "tomato:ai:rl:day:" + LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).format(DAY_FMT);
        RateLimitResult daily = checkWindow(dayKey, 86_400L, properties.dailyBudget(), false);
        return daily.allowed();
    }

    public void recordProviderSuccess() {
        consecutiveFailures.set(0);
        cooldownUntilMs.set(0L);
    }

    public void recordProviderFailure(Integer httpStatus, Long retryAfterSeconds) {
        long nowMs = clock.millis();
        if (httpStatus != null && httpStatus == 429) {
            long cooldownMs = retryAfterSeconds != null
                    ? Math.min(MAX_COOLDOWN_MS, Math.max(MIN_COOLDOWN_MS, retryAfterSeconds * 1000L))
                    : properties.circuitBreakerCooldownSeconds() * 1000L;
            cooldownUntilMs.set(nowMs + cooldownMs);
            consecutiveFailures.incrementAndGet();
            return;
        }
        int failures = consecutiveFailures.incrementAndGet();
        if (failures >= properties.circuitBreakerFailureThreshold()) {
            long cooldownMs = properties.circuitBreakerCooldownSeconds() * 1000L;
            cooldownUntilMs.set(nowMs + cooldownMs);
            log.warn("AI provider circuit breaker opened for {}s after {} consecutive failures",
                    properties.circuitBreakerCooldownSeconds(), failures);
        }
    }

    public boolean isCircuitOpen() {
        return clock.millis() < cooldownUntilMs.get();
    }

    public void resetCircuitForTests() {
        consecutiveFailures.set(0);
        cooldownUntilMs.set(0L);
    }

    @SuppressWarnings("unchecked")
    private RateLimitResult checkWindow(String key, long windowSeconds, int limit, boolean failOpenOnRedisError) {
        try {
            List<Object> res = redisTemplate.execute(windowScript, List.of(key), Long.toString(windowSeconds));
            if (res == null || res.size() < 2) {
                return new RateLimitResult(failOpenOnRedisError, windowSeconds);
            }
            long count = ((Number) res.get(0)).longValue();
            long ttl = Math.max(1L, ((Number) res.get(1)).longValue());
            return new RateLimitResult(count <= limit, ttl);
        } catch (DataAccessException ex) {
            log.warn("Redis rate-limit check failed for prefix: {}", ex.getClass().getSimpleName());
            // Fail open for authenticated support requests (falls back cleanly), fail closed for external AI quota.
            return new RateLimitResult(failOpenOnRedisError, windowSeconds);
        }
    }
}
