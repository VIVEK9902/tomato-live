package com.tomato.live.evaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.SharedContainers;
import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.actor.repository.ActorRepository;
import com.tomato.live.actor.service.ActorProvisioningService;
import com.tomato.live.actor.service.ActorProvisioningService.ProvisionedActor;
import com.tomato.live.auth.service.JwtTokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"tomato.eval.enabled=true", "tomato.dispatch.enabled=false"})
@AutoConfigureMockMvc
@Import(EvalAndAuthIT.TestAdminProbeConfig.class)
class EvalAndAuthIT {

    @TestConfiguration
    static class TestAdminProbeConfig {
        @RestController
        static class AdminOnlyProbeController {
            @GetMapping("/api/test-admin-only")
            @PreAuthorize("hasRole('ADMIN')")
            public Map<String, String> adminOnly() {
                return Map.of("ok", "true");
            }
        }
    }

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        SharedContainers.registerProperties(registry);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private ActorRepository actorRepository;

    @Autowired
    private ActorProvisioningService actorProvisioningService;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private JwtDecoder jwtDecoder;

    @BeforeEach
    void cleanActors() {
        SharedContainers.resetDatabase(jdbcTemplate);
    }

    @Test
    void provisionsExactContractShapeWithNoAdminAndIndependentCalls() throws Exception {
        String payload = """
                {
                  "riders": 2,
                  "restaurants": 1,
                  "customers": 1,
                  "near": {"lat": 16.5062, "lng": 80.6480},
                  "rider_capacity": 3,
                  "role": "ADMIN",
                  "admins": 5
                }
                """;

        MvcResult first = mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.riders.length()").value(2))
                .andExpect(jsonPath("$.restaurants.length()").value(1))
                .andExpect(jsonPath("$.customers.length()").value(1))
                .andExpect(jsonPath("$.riders[0].capacity").value(3))
                .andExpect(jsonPath("$.riders[0].id").isString())
                .andExpect(jsonPath("$.riders[0].token").isString())
                .andExpect(jsonPath("$.admins").doesNotExist())
                .andExpect(jsonPath("$.data").doesNotExist())
                .andReturn();

        JsonNode firstJson = objectMapper.readTree(first.getResponse().getContentAsString());
        assertThat(firstJson.fieldNames()).toIterable()
                .containsExactlyInAnyOrder("riders", "restaurants", "customers");

        MvcResult second = mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode secondJson = objectMapper.readTree(second.getResponse().getContentAsString());

        Set<String> allIds = new HashSet<>();
        collectIds(firstJson, allIds);
        collectIds(secondJson, allIds);
        assertThat(allIds).hasSize(8);

        Integer adminCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM actors WHERE role = 'ADMIN'",
                Integer.class
        );
        assertThat(adminCount).isZero();
    }

    @Test
    void allowsZeroCountsAndReturnsEmptyArrays() throws Exception {
        String payload = """
                {
                  "riders": 0,
                  "restaurants": 0,
                  "customers": 2,
                  "near": {"lat": 16.5062, "lng": 80.6480},
                  "rider_capacity": 2
                }
                """;

        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.riders").isArray())
                .andExpect(jsonPath("$.riders.length()").value(0))
                .andExpect(jsonPath("$.restaurants").isArray())
                .andExpect(jsonPath("$.restaurants.length()").value(0))
                .andExpect(jsonPath("$.customers.length()").value(2));
    }

    @Test
    void rejectsInvalidRequestsBeforeAnyDatabaseInsert() throws Exception {
        List<String> invalidPayloads = List.of(
                """
                {"riders": -1, "restaurants": 1, "customers": 1, "near": {"lat": 16.5, "lng": 80.6}, "rider_capacity": 2}
                """,
                """
                {"riders": 1, "restaurants": 1, "customers": 1, "near": {"lat": 95.0, "lng": 80.6}, "rider_capacity": 2}
                """,
                """
                {"riders": 1, "restaurants": 1, "customers": 1, "near": {"lat": 16.5, "lng": 200.0}, "rider_capacity": 2}
                """,
                """
                {"riders": 1, "restaurants": 1, "customers": 1, "near": {"lat": 16.5, "lng": 80.6}, "rider_capacity": 0}
                """,
                """
                {"riders": 1, "restaurants": 1, "customers": 1, "rider_capacity": 2}
                """,
                """
                {"riders": 1, "restaurants": 1, "customers": 1, "near": {"lat": 16.5, "lng": 80.6}, "rider_capacity": 2
                """,
                ""
        );

        for (String invalid : invalidPayloads) {
            mockMvc.perform(post("/api/eval/actors")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(invalid))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").isNotEmpty())
                    .andExpect(jsonPath("$.error.message").isNotEmpty())
                    .andExpect(jsonPath("$.error.request_id").isNotEmpty());
        }

        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM actors", Integer.class);
        assertThat(count).isZero();
    }

    @Test
    void authMeAndRoleChecksEnforceIdentityRolesAndDisabledStatus() throws Exception {
        String evalPayload = """
                {
                  "riders": 1,
                  "restaurants": 1,
                  "customers": 1,
                  "near": {"lat": 16.5062, "lng": 80.6480},
                  "rider_capacity": 2
                }
                """;
        MvcResult result = mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(evalPayload))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());

        String riderId = json.get("riders").get(0).get("id").asText();
        String riderToken = json.get("riders").get(0).get("token").asText();
        String restaurantId = json.get("restaurants").get(0).get("id").asText();
        String restaurantToken = json.get("restaurants").get(0).get("token").asText();
        String customerId = json.get("customers").get(0).get("id").asText();
        String customerToken = json.get("customers").get(0).get("token").asText();

        // Anonymous request returns 401 JSON envelope
        mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));

        // Invalid token returns 401 JSON envelope
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer invalid.jwt.token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));

        // Customer cannot override identity via query param
        mockMvc.perform(get("/api/auth/me")
                        .param("id", riderId)
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(customerId))
                .andExpect(jsonPath("$.role").value("CUSTOMER"))
                .andExpect(jsonPath("$.display_name").isString())
                .andExpect(jsonPath("$.capacity").doesNotExist())
                .andExpect(jsonPath("$.token").doesNotExist());

        // Restaurant works
        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + restaurantToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(restaurantId))
                .andExpect(jsonPath("$.role").value("RESTAURANT"))
                .andExpect(jsonPath("$.capacity").doesNotExist());

        // Rider includes capacity
        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + riderToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(riderId))
                .andExpect(jsonPath("$.role").value("RIDER"))
                .andExpect(jsonPath("$.capacity").value(2));

        // Non-admin gets 403 JSON on admin-only route
        mockMvc.perform(get("/api/test-admin-only")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.error.request_id").isNotEmpty());

        // Admin issued via isolated service fixture succeeds
        ProvisionedActor admin = actorProvisioningService.createAdmin("IT-Admin");
        String adminToken = jwtTokenService.issueToken(admin.id(), ActorRole.ADMIN, 300).token();
        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(admin.id().toString()))
                .andExpect(jsonPath("$.role").value("ADMIN"));
        mockMvc.perform(get("/api/test-admin-only")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value("true"));

        // Disabled actor is rejected even with valid unexpired JWT
        actorRepository.setActive(UUID.fromString(customerId), false);
        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
    }

    @Test
    void databaseRollsBackPartialProvisioningOnConstraintFailure() {
        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status -> {
            UUID actorId = UUID.randomUUID();
            jdbcTemplate.update(
                    "INSERT INTO actors (id, role, display_name, is_active) VALUES (?, 'RIDER', 'Bad-Rider', TRUE)",
                    actorId
            );
            // Violates chk_rider_capacity_positive (capacity must be > 0)
            jdbcTemplate.update(
                    "INSERT INTO rider_profiles (actor_id, role, capacity) VALUES (?, 'RIDER', 0)",
                    actorId
            );
        })).isInstanceOf(Exception.class);

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM actors", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM rider_profiles", Integer.class)).isZero();
    }

    @Test
    void compositeForeignKeyPreventsRoleProfileMismatch() {
        UUID customerId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO actors (id, role, display_name, is_active) VALUES (?, 'CUSTOMER', 'Cust-1', TRUE)",
                customerId
        );

        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO rider_profiles (actor_id, role, capacity) VALUES (?, 'RIDER', 2)",
                customerId
        )).isInstanceOf(Exception.class);
    }

    @Test
    void provisionsRepresentativeEvaluationBatchAndMeasuresDuration() throws Exception {
        String payload = """
                {
                  "riders": 100,
                  "restaurants": 10,
                  "customers": 300,
                  "near": {"lat": 16.5062, "lng": 80.6480},
                  "rider_capacity": 2
                }
                """;

        long startNanos = System.nanoTime();
        MvcResult result = mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.riders.length()").value(100))
                .andExpect(jsonPath("$.restaurants.length()").value(10))
                .andExpect(jsonPath("$.customers.length()").value(300))
                .andReturn();
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        System.out.println("Eval batch (100 riders, 10 restaurants, 300 customers = 410 actors) provisioned in " + elapsedMs + " ms");

        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        Set<String> uniqueIds = new HashSet<>();
        collectIds(json, uniqueIds);
        assertThat(uniqueIds).hasSize(410);

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM actors", Integer.class)).isEqualTo(410);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM rider_profiles WHERE capacity = 2", Integer.class)).isEqualTo(100);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM restaurant_profiles", Integer.class)).isEqualTo(10);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM customer_profiles", Integer.class)).isEqualTo(300);

        // Spot-check decoded JWT claims for each role without printing token values
        Jwt riderJwt = jwtDecoder.decode(json.get("riders").get(0).get("token").asText());
        assertThat(riderJwt.getClaimAsString("role")).isEqualTo("RIDER");
        Jwt restaurantJwt = jwtDecoder.decode(json.get("restaurants").get(0).get("token").asText());
        assertThat(restaurantJwt.getClaimAsString("role")).isEqualTo("RESTAURANT");
        Jwt customerJwt = jwtDecoder.decode(json.get("customers").get(0).get("token").asText());
        assertThat(customerJwt.getClaimAsString("role")).isEqualTo("CUSTOMER");
    }

    private static void collectIds(JsonNode root, Set<String> target) {
        for (String key : List.of("riders", "restaurants", "customers")) {
            for (JsonNode entry : root.get(key)) {
                target.add(entry.get("id").asText());
            }
        }
    }
}
