package com.tomato.live.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.SharedContainers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "tomato.eval.enabled=true",
                "tomato.dispatch.enabled=false",
                "tomato.cors.allowed-origins=http://localhost:5173,https://demo.tomato.test",
                "tomato.ai.enabled=false"
        }
)
class CorsIT {

    private static final String ALLOWED_ORIGIN = "http://localhost:5173";
    private static final String DISALLOWED_ORIGIN = "https://evil.example";

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        SharedContainers.registerProperties(registry);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @BeforeEach
    void reset() {
        SharedContainers.resetDatabase(jdbcTemplate);
        SharedContainers.resetRedis(redisTemplate);
    }

    private String url(String path) {
        return "http://127.0.0.1:" + port + path;
    }

    @Test
    void allowsConfiguredOriginPreflightWithoutCredentials() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url("/api/orders")))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", ALLOWED_ORIGIN)
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "Authorization, Content-Type, Idempotency-Key, X-Request-Id")
                .build();

        HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());

        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.headers().firstValue("Access-Control-Allow-Origin")).contains(ALLOWED_ORIGIN);
        assertThat(res.headers().firstValue("Access-Control-Allow-Credentials")).isEmpty();
        String allowMethods = res.headers().firstValue("Access-Control-Allow-Methods").orElse("");
        assertThat(allowMethods).contains("GET", "POST", "OPTIONS");
        String allowHeaders = res.headers().firstValue("Access-Control-Allow-Headers").orElse("").toLowerCase();
        assertThat(allowHeaders).contains("authorization", "content-type", "idempotency-key", "x-request-id");
    }

    @Test
    void deniesDisallowedOriginPreflight() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url("/api/orders")))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", DISALLOWED_ORIGIN)
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "Authorization, Content-Type")
                .build();

        HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());

        assertThat(res.statusCode()).isEqualTo(403);
        assertThat(res.headers().firstValue("Access-Control-Allow-Origin")).isEmpty();
    }

    @Test
    void unauthorizedCrossOriginRequestReturnsJsonEnvelopeWithCorsAndExposedHeaders() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url("/api/orders/123")))
                .GET()
                .header("Origin", ALLOWED_ORIGIN)
                .build();

        HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());

        assertThat(res.statusCode()).isEqualTo(401);
        assertThat(res.headers().firstValue("Access-Control-Allow-Origin")).contains(ALLOWED_ORIGIN);
        assertThat(res.headers().firstValue("Access-Control-Allow-Credentials")).isEmpty();
        String exposed = res.headers().firstValue("Access-Control-Expose-Headers").orElse("").toLowerCase();
        assertThat(exposed).contains("retry-after", "x-request-id");
        assertThat(res.headers().firstValue("X-Request-Id")).isPresent();
        JsonNode json = objectMapper.readTree(res.body());
        assertThat(json.path("error").path("code").asText()).isEqualTo("UNAUTHORIZED");
    }

    @Test
    void authorizedCrossOriginRequestsAndSseStreamSucceed() throws Exception {
        String evalPayload = """
                {"riders":1,"restaurants":1,"customers":1,"near":{"lat":16.5062,"lng":80.6480},"rider_capacity":2}
                """;
        HttpResponse<String> evalRes = httpClient.send(
                HttpRequest.newBuilder(URI.create(url("/api/eval/actors")))
                        .POST(HttpRequest.BodyPublishers.ofString(evalPayload))
                        .header("Origin", ALLOWED_ORIGIN)
                        .header("Content-Type", "application/json")
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertThat(evalRes.statusCode()).isEqualTo(200);
        assertThat(evalRes.headers().firstValue("Access-Control-Allow-Origin")).contains(ALLOWED_ORIGIN);
        JsonNode actors = objectMapper.readTree(evalRes.body());
        String customerToken = actors.path("customers").get(0).path("token").asText();
        String restaurantId = actors.path("restaurants").get(0).path("id").asText();

        HttpResponse<String> meRes = httpClient.send(
                HttpRequest.newBuilder(URI.create(url("/api/auth/me")))
                        .GET()
                        .header("Origin", ALLOWED_ORIGIN)
                        .header("Authorization", "Bearer " + customerToken)
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertThat(meRes.statusCode()).isEqualTo(200);
        assertThat(meRes.headers().firstValue("Access-Control-Allow-Origin")).contains(ALLOWED_ORIGIN);

        String orderPayload = """
                {"restaurant_id":"%s","total":250.00}
                """.formatted(restaurantId);
        HttpResponse<String> orderRes = httpClient.send(
                HttpRequest.newBuilder(URI.create(url("/api/orders")))
                        .POST(HttpRequest.BodyPublishers.ofString(orderPayload))
                        .header("Origin", ALLOWED_ORIGIN)
                        .header("Authorization", "Bearer " + customerToken)
                        .header("Content-Type", "application/json")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertThat(orderRes.statusCode()).isEqualTo(201);
        assertThat(orderRes.headers().firstValue("Access-Control-Allow-Origin")).contains(ALLOWED_ORIGIN);
        String orderId = objectMapper.readTree(orderRes.body()).path("id").asText();

        HttpRequest sseReq = HttpRequest.newBuilder(URI.create(url("/api/orders/" + orderId + "/track")))
                .GET()
                .timeout(Duration.ofSeconds(10))
                .header("Origin", ALLOWED_ORIGIN)
                .header("Authorization", "Bearer " + customerToken)
                .header("Accept", "text/event-stream")
                .build();

        HttpResponse<java.io.InputStream> sseRes = httpClient.send(sseReq, HttpResponse.BodyHandlers.ofInputStream());
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(sseRes.body(), StandardCharsets.UTF_8))) {
            assertThat(sseRes.statusCode()).isEqualTo(200);
            assertThat(sseRes.headers().firstValue("Content-Type").orElse("")).contains("text/event-stream");
            assertThat(sseRes.headers().firstValue("Access-Control-Allow-Origin")).contains(ALLOWED_ORIGIN);
            assertThat(sseRes.headers().firstValue("Access-Control-Allow-Credentials")).isEmpty();

            boolean sawSnapshot = false;
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.equals("event:snapshot") || line.equals("event: snapshot")) {
                    sawSnapshot = true;
                    break;
                }
            }
            assertThat(sawSnapshot).isTrue();
        }
    }
}
