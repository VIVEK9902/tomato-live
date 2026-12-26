package com.tomato.live.health;

import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class InfrastructureHealthIndicatorTest {

    @Test
    void reportsUpWhenBothStoresSucceed() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        RedisConnectionFactory connectionFactory = mock(RedisConnectionFactory.class);
        RedisConnection connection = mock(RedisConnection.class);

        when(jdbcTemplate.queryForObject("SELECT 1", Integer.class)).thenReturn(1);
        when(connectionFactory.getConnection()).thenReturn(connection);
        when(connection.ping()).thenReturn("PONG");

        InfrastructureHealthIndicator indicator = new InfrastructureHealthIndicator(jdbcTemplate, connectionFactory);
        Health health = indicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("postgres", "UP").containsEntry("redis", "UP");
    }

    @Test
    void reportsDownWhenRedisFails() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        RedisConnectionFactory connectionFactory = mock(RedisConnectionFactory.class);

        when(jdbcTemplate.queryForObject("SELECT 1", Integer.class)).thenReturn(1);
        when(connectionFactory.getConnection()).thenThrow(new IllegalStateException("Redis unavailable"));

        InfrastructureHealthIndicator indicator = new InfrastructureHealthIndicator(jdbcTemplate, connectionFactory);
        Health health = indicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsEntry("postgres", "UP").containsEntry("redis", "DOWN");
    }
}
