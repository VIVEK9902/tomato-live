package com.tomato.live;

import com.redis.testcontainers.RedisContainer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.security.SecureRandom;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"tomato.dispatch.enabled=false"})
@AutoConfigureMockMvc
@Testcontainers
class TomatoLiveApplicationIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16.8-alpine"));

    @Container
    static final RedisContainer REDIS =
            new RedisContainer(DockerImageName.parse("redis:7.4.2-alpine"));

    @DynamicPropertySource
    static void registerDynamicProperties(DynamicPropertyRegistry registry) {
        byte[] keyBytes = new byte[32];
        new SecureRandom().nextBytes(keyBytes);
        String testSecret = Base64.getEncoder().encodeToString(keyBytes);
        byte[] webhookBytes = new byte[24];
        new SecureRandom().nextBytes(webhookBytes);
        String webhookSecret = java.util.HexFormat.of().formatHex(webhookBytes);
        registry.add("spring.data.redis.url", () -> "redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379));
        registry.add("tomato.security.jwt-secret", () -> testSecret);
        registry.add("tomato.payments.webhook-secret", () -> webhookSecret);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private RedisConnectionFactory redisConnectionFactory;

    @Test
    void contextLoadsAndStoresAreReachable() {
        String stage = jdbcTemplate.queryForObject(
                "SELECT schema_stage FROM service_metadata WHERE service_key = ?",
                String.class,
                "tomato-live"
        );
        assertThat(stage).isEqualTo("phase-01-foundation");

        try (RedisConnection connection = redisConnectionFactory.getConnection()) {
            assertThat(connection.ping()).isEqualToIgnoringCase("PONG");
        }
    }

    @Test
    void rootEndpointReturnsServiceInfoAndDocsLink() throws Exception {
        mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.service").value("tomato-live"))
                .andExpect(jsonPath("$.docs_url").value("/docs"))
                .andExpect(jsonPath("$.openapi_url").value("/v3/api-docs"))
                .andExpect(jsonPath("$.health_url").value("/actuator/health"));
    }

    @Test
    void healthEndpointReportsUpWithoutDetails() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components").doesNotExist());
    }

    @Test
    void docsRedirectAndOpenApiJsonArePublic() throws Exception {
        mockMvc.perform(get("/docs"))
                .andExpect(status().is3xxRedirection());

        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openapi").exists())
                .andExpect(jsonPath("$.info.title").value("Tomato Live API"));
    }

    @Test
    void protectedEndpointRejectsAnonymousRequestWithJsonError() throws Exception {
        mockMvc.perform(get("/api/orders/123"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.error.message").value("Authentication required"))
                .andExpect(jsonPath("$.error.request_id").isNotEmpty());
    }
}
