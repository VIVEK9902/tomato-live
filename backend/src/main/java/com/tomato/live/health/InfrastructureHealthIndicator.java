package com.tomato.live.health;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Verifies live connectivity to both PostgreSQL (SELECT 1) and Redis (PING).
 * Details are suppressed on the public /actuator/health endpoint via show-details: never.
 */
@Component("infrastructure")
public class InfrastructureHealthIndicator implements HealthIndicator {

    private static final Logger log = LoggerFactory.getLogger(InfrastructureHealthIndicator.class);

    private final JdbcTemplate jdbcTemplate;
    private final RedisConnectionFactory redisConnectionFactory;

    public InfrastructureHealthIndicator(
            JdbcTemplate jdbcTemplate,
            RedisConnectionFactory redisConnectionFactory
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.redisConnectionFactory = redisConnectionFactory;
    }

    @Override
    public Health health() {
        boolean postgresUp = checkPostgres();
        boolean redisUp = checkRedis();

        Health.Builder builder = (postgresUp && redisUp) ? Health.up() : Health.down();
        return builder
                .withDetail("postgres", postgresUp ? "UP" : "DOWN")
                .withDetail("redis", redisUp ? "UP" : "DOWN")
                .build();
    }

    private boolean checkPostgres() {
        try {
            Integer result = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            return Integer.valueOf(1).equals(result);
        } catch (Exception ex) {
            log.warn("PostgreSQL health check failed: {}", ex.getClass().getSimpleName());
            return false;
        }
    }

    private boolean checkRedis() {
        try (RedisConnection connection = redisConnectionFactory.getConnection()) {
            String pong = connection.ping();
            return "PONG".equalsIgnoreCase(pong);
        } catch (Exception ex) {
            log.warn("Redis health check failed: {}", ex.getClass().getSimpleName());
            return false;
        }
    }
}
