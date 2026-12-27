package com.tomato.live;

import com.redis.testcontainers.RedisContainer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * Shared singleton Testcontainers for Phase 03+ integration tests so PostgreSQL 16
 * and Redis 7 start once per Maven failsafe run instead of restarting per test class.
 */
public final class SharedContainers {

    public static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16.8-alpine"));

    public static final RedisContainer REDIS =
            new RedisContainer(DockerImageName.parse("redis:7.4.2-alpine"));

    private static final String TEST_JWT_SECRET = generateBase64Secret();
    private static final String TEST_WEBHOOK_SECRET = generateHexSecret();

    static {
        POSTGRES.start();
        REDIS.start();
    }

    private SharedContainers() {
    }

    public static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.url", () -> "redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379));
        registry.add("tomato.security.jwt-secret", () -> TEST_JWT_SECRET);
        registry.add("tomato.payments.webhook-secret", () -> TEST_WEBHOOK_SECRET);
    }

    public static void resetDatabase(JdbcTemplate jdbcTemplate) {
        // Safety guard: refuse to truncate unless connected to this disposable Testcontainers database.
        String actualUrl = jdbcTemplate.execute((java.sql.Connection conn) -> conn.getMetaData().getURL());
        String expectedBase = POSTGRES.getJdbcUrl();
        if (actualUrl == null || !actualUrl.startsWith(expectedBase.split("\\?")[0])) {
            throw new IllegalStateException("Refusing to truncate non-Testcontainers database!");
        }
        jdbcTemplate.execute("TRUNCATE TABLE actors CASCADE");
    }

    public static void resetRedis(org.springframework.data.redis.core.StringRedisTemplate redisTemplate) {
        // Safety guard: refuse to flush unless connected to this disposable Testcontainers Redis instance.
        var factory = redisTemplate.getConnectionFactory();
        if (factory instanceof org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory lcf) {
            int expectedPort = REDIS.getMappedPort(6379);
            if (lcf.getPort() != expectedPort) {
                throw new IllegalStateException("Refusing to flush non-Testcontainers Redis port " + lcf.getPort());
            }
        } else {
            throw new IllegalStateException("Unexpected RedisConnectionFactory type");
        }
        redisTemplate.execute((org.springframework.data.redis.core.RedisCallback<Void>) conn -> {
            conn.serverCommands().flushDb();
            return null;
        });
    }

    public static String testJwtSecret() {
        return TEST_JWT_SECRET;
    }

    public static String testWebhookSecret() {
        return TEST_WEBHOOK_SECRET;
    }

    private static String generateBase64Secret() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static String generateHexSecret() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        return java.util.HexFormat.of().formatHex(bytes);
    }
}
