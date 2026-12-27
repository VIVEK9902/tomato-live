package com.tomato.live.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.SharedContainers;
import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.actor.service.ActorProvisioningService;
import com.tomato.live.actor.service.ActorProvisioningService.ProvisionedActor;
import com.tomato.live.actor.service.ActorProvisioningService.ProvisionedBatch;
import com.tomato.live.auth.model.AuthenticatedActor;
import com.tomato.live.auth.service.JwtTokenService;
import com.tomato.live.order.dto.CreateOrderRequest;
import com.tomato.live.order.dto.LocationDto;
import com.tomato.live.order.dto.OrderResponse;
import com.tomato.live.order.dto.UpdateOrderStatusRequest;
import com.tomato.live.order.service.OrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "tomato.eval.enabled=true",
        "tomato.dispatch.enabled=false",
        "spring.datasource.hikari.connection-timeout=15000"
})
@AutoConfigureMockMvc
class OrderIT {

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
    private ActorProvisioningService actorProvisioningService;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private OrderService orderService;

    private ProvisionedActor customerA;
    private ProvisionedActor customerB;
    private ProvisionedActor restaurantA;
    private ProvisionedActor restaurantB;
    private ProvisionedActor riderA;
    private ProvisionedActor riderB;
    private ProvisionedActor admin;

    private String customerAToken;
    private String customerBToken;
    private String restaurantAToken;
    private String restaurantBToken;
    private String riderAToken;
    private String riderBToken;
    private String adminToken;

    @BeforeEach
    void setUpFixtures() {
        SharedContainers.resetDatabase(jdbcTemplate);

        ProvisionedBatch batch = actorProvisioningService.provisionEvaluationBatch(2, 2, 2, 16.5062, 80.6480, 2);
        customerA = batch.customers().get(0);
        customerB = batch.customers().get(1);
        restaurantA = batch.restaurants().get(0);
        restaurantB = batch.restaurants().get(1);
        riderA = batch.riders().get(0);
        riderB = batch.riders().get(1);
        admin = actorProvisioningService.createAdmin("IT-Admin");

        customerAToken = jwtTokenService.issueToken(customerA.id(), ActorRole.CUSTOMER);
        customerBToken = jwtTokenService.issueToken(customerB.id(), ActorRole.CUSTOMER);
        restaurantAToken = jwtTokenService.issueToken(restaurantA.id(), ActorRole.RESTAURANT);
        restaurantBToken = jwtTokenService.issueToken(restaurantB.id(), ActorRole.RESTAURANT);
        riderAToken = jwtTokenService.issueToken(riderA.id(), ActorRole.RIDER);
        riderBToken = jwtTokenService.issueToken(riderB.id(), ActorRole.RIDER);
        adminToken = jwtTokenService.issueToken(admin.id(), ActorRole.ADMIN);
    }

    @Test
    void createsOrderWithExplicitAndDefaultLocationAndValidatesInputs() throws Exception {
        String explicitBody = """
                {
                  "restaurant_id": "%s",
                  "total": 250.00,
                  "delivery_location": {"lat": 16.5100, "lng": 80.6500}
                }
                """.formatted(restaurantA.id());

        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + customerAToken)
                        .header("Idempotency-Key", "key-explicit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(explicitBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isString())
                .andExpect(jsonPath("$.status").value("PLACED"))
                .andExpect(jsonPath("$.total").value(250.00))
                .andExpect(jsonPath("$.payment_status").value("PENDING"))
                .andExpect(jsonPath("$.customer_id").value(customerA.id().toString()))
                .andExpect(jsonPath("$.restaurant_id").value(restaurantA.id().toString()))
                .andExpect(jsonPath("$.assigned_rider_id").doesNotExist());

        // Omitted delivery_location falls back to customer default coordinates
        String minimalBody = """
                {"restaurant_id": "%s", "total": 99.5}
                """.formatted(restaurantA.id());

        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + customerAToken)
                        .header("Idempotency-Key", "key-default-loc")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(minimalBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.delivery_location.lat").isNumber())
                .andExpect(jsonPath("$.delivery_location.lng").isNumber())
                .andExpect(jsonPath("$.total").value(99.50));

        // Missing Idempotency-Key -> 400
        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + customerAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(minimalBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MISSING_HEADER"));

        // Anonymous -> 401
        mockMvc.perform(post("/api/orders")
                        .header("Idempotency-Key", "k-anon")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(minimalBody))
                .andExpect(status().isUnauthorized());

        // Restaurant cannot create order -> 403
        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + restaurantAToken)
                        .header("Idempotency-Key", "k-rest")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(minimalBody))
                .andExpect(status().isForbidden());

        // Invalid restaurant, negative total, 3 decimals, bad coordinates
        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + customerAToken)
                        .header("Idempotency-Key", "k-bad-rest")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"restaurant_id": "%s", "total": 100}
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isNotFound());

        // Failed creation above must NOT poison a subsequent retry with the same key!
        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + customerAToken)
                        .header("Idempotency-Key", "k-bad-rest")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(minimalBody))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + customerAToken)
                        .header("Idempotency-Key", "k-neg")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"restaurant_id": "%s", "total": -10}
                                """.formatted(restaurantA.id())))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + customerAToken)
                        .header("Idempotency-Key", "k-3dec")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"restaurant_id": "%s", "total": 10.123}
                                """.formatted(restaurantA.id())))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + customerAToken)
                        .header("Idempotency-Key", "k-bad-coord")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"restaurant_id": "%s", "total": 10, "delivery_location": {"lat": 99.0, "lng": 80.6}}
                                """.formatted(restaurantA.id())))
                .andExpect(status().isBadRequest());
    }

    @Test
    void enforcesIdempotencyAcrossDecimalsKeyOrderCustomersAndStatusChanges() throws Exception {
        String body1 = """
                {"restaurant_id": "%s", "total": 250, "delivery_location": {"lat": 16.51, "lng": 80.65}}
                """.formatted(restaurantA.id());
        String body2Reordered = """
                {"delivery_location": {"lng": 80.6500, "lat": 16.5100}, "total": 250.00, "restaurant_id": "%s"}
                """.formatted(restaurantA.id());
        String bodyDifferentTotal = """
                {"restaurant_id": "%s", "total": 300.00, "delivery_location": {"lat": 16.51, "lng": 80.65}}
                """.formatted(restaurantA.id());

        String orderId = createOrder(customerAToken, "same-key", body1).get("id").asText();

        // Equivalent decimal and different JSON property ordering replay same order ID
        JsonNode replay = createOrder(customerAToken, "same-key", body2Reordered);
        assertThat(replay.get("id").asText()).isEqualTo(orderId);
        assertThat(replay.get("status").asText()).isEqualTo("PLACED");

        // Different payload with same key -> 409 IDEMPOTENCY_KEY_REUSED
        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + customerAToken)
                        .header("Idempotency-Key", "same-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bodyDifferentTotal))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_KEY_REUSED"));

        // Different customer with same key creates an independent order
        String customerBOrderId = createOrder(customerBToken, "same-key", body1).get("id").asText();
        assertThat(customerBOrderId).isNotEqualTo(orderId);

        // Move orderA to ACCEPTED (via paid test fixture) and replay original create request
        jdbcTemplate.update("UPDATE orders SET paid_at = CURRENT_TIMESTAMP WHERE id = ?", UUID.fromString(orderId));
        mockMvc.perform(post("/api/orders/{id}/status", orderId)
                        .header("Authorization", "Bearer " + restaurantAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));

        JsonNode replayAfterAccept = createOrder(customerAToken, "same-key", body2Reordered);
        assertThat(replayAfterAccept.get("id").asText()).isEqualTo(orderId);
        assertThat(replayAfterAccept.get("status").asText()).isEqualTo("PLACED");

        // Authoritative GET still shows ACCEPTED (never reset by idempotent replay)
        mockMvc.perform(get("/api/orders/{id}", orderId)
                        .header("Authorization", "Bearer " + customerAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
    }

    @Test
    void handles20ConcurrentIdenticalCreationsWithSinglePersistedOrder() throws Exception {
        int threads = 20;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        AuthenticatedActor actor = new AuthenticatedActor(customerA.id(), ActorRole.CUSTOMER, customerA.displayName(), null);
        CreateOrderRequest req = new CreateOrderRequest(
                restaurantA.id().toString(),
                new BigDecimal("250.00"),
                new LocationDto(16.5100, 80.6500)
        );

        try {
            List<Future<OrderResponse>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    return orderService.createOrder(actor, "concurrent-key-20", req);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            Set<String> orderIds = futures.stream()
                    .map(f -> {
                        try {
                            return f.get(15, TimeUnit.SECONDS).id();
                        } catch (Exception ex) {
                            throw new RuntimeException(ex);
                        }
                    })
                    .collect(Collectors.toSet());

            assertThat(orderIds).hasSize(1);
            UUID onlyOrderId = UUID.fromString(orderIds.iterator().next());
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM order_status_history WHERE order_id = ?",
                    Integer.class,
                    onlyOrderId
            )).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM order_idempotency", Integer.class)).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void enforcesLifecycleTransitionsOwnershipPaymentGateAndPagination() throws Exception {
        String body = """
                {"restaurant_id": "%s", "total": 180.00, "delivery_location": {"lat": 16.51, "lng": 80.65}}
                """.formatted(restaurantA.id());
        String orderId = createOrder(customerAToken, "lifecycle-1", body).get("id").asText();

        // Cross-customer and cross-restaurant reads return 404
        mockMvc.perform(get("/api/orders/{id}", orderId).header("Authorization", "Bearer " + customerBToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/orders/{id}", orderId).header("Authorization", "Bearer " + restaurantBToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/orders/{id}", orderId).header("Authorization", "Bearer " + riderAToken))
                .andExpect(status().isNotFound());

        // Unpaid acceptance fails with 409 PAYMENT_REQUIRED
        mockMvc.perform(post("/api/orders/{id}/status", orderId)
                        .header("Authorization", "Bearer " + restaurantAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_REQUIRED"));

        // Cross-restaurant acceptance fails with 403
        mockMvc.perform(post("/api/orders/{id}/status", orderId)
                        .header("Authorization", "Bearer " + restaurantBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isForbidden());

        // Paid fixture (isolated DB update; real payment webhook lands in Phase 05)
        jdbcTemplate.update("UPDATE orders SET paid_at = CURRENT_TIMESTAMP WHERE id = ?", UUID.fromString(orderId));

        // Skip PLACED -> READY fails with 409 INVALID_TRANSITION
        mockMvc.perform(post("/api/orders/{id}/status", orderId)
                        .header("Authorization", "Bearer " + restaurantAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"READY\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("INVALID_TRANSITION"));

        // PLACED -> ACCEPTED -> READY
        mockMvc.perform(post("/api/orders/{id}/status", orderId)
                        .header("Authorization", "Bearer " + restaurantAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.payment_status").value("PAID"));

        mockMvc.perform(post("/api/orders/{id}/status", orderId)
                        .header("Authorization", "Bearer " + restaurantAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"READY\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"));

        // Unassigned rider cannot pick up -> 409 RIDER_NOT_ASSIGNED
        mockMvc.perform(post("/api/orders/{id}/status", orderId)
                        .header("Authorization", "Bearer " + riderAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"PICKED_UP\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("RIDER_NOT_ASSIGNED"));

        // Customer cannot cancel READY order
        mockMvc.perform(post("/api/orders/{id}/status", orderId)
                        .header("Authorization", "Bearer " + customerAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CANCELLED\"}"))
                .andExpect(status().isForbidden());

        // Scoped listing shows READY order to customerA, restaurantA, admin, not customerB
        mockMvc.perform(get("/api/orders?page=0&size=20&status=READY")
                        .header("Authorization", "Bearer " + customerAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_elements").value(1))
                .andExpect(jsonPath("$.orders[0].id").value(orderId));
        mockMvc.perform(get("/api/orders?page=0&size=20&status=READY")
                        .header("Authorization", "Bearer " + customerBToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_elements").value(0));
        mockMvc.perform(get("/api/orders?page=0&size=20&status=READY")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_elements").value(1));

        // Assign rider via real accepted offer + assignment fixture (strict FK & active-assignment check)
        UUID fixtureOfferId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO rider_offers (id, order_id, rider_id, status, dispatch_round, offered_at, expires_at, accepted_at, distance_meters)
                VALUES (?, ?, ?, 'ACCEPTED', 1, clock_timestamp() - interval '5 seconds', clock_timestamp() + interval '25 seconds', clock_timestamp(), 150.0)
                """,
                fixtureOfferId,
                UUID.fromString(orderId),
                riderA.id()
        );
        jdbcTemplate.update(
                "INSERT INTO rider_assignments (order_id, rider_id, offer_id, assigned_at) VALUES (?, ?, ?, clock_timestamp())",
                UUID.fromString(orderId),
                riderA.id(),
                fixtureOfferId
        );
        jdbcTemplate.update(
                "UPDATE orders SET assigned_rider_id = ? WHERE id = ?",
                riderA.id(),
                UUID.fromString(orderId)
        );

        // Wrong rider rejected
        mockMvc.perform(post("/api/orders/{id}/status", orderId)
                        .header("Authorization", "Bearer " + riderBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"PICKED_UP\"}"))
                .andExpect(status().isForbidden());

        // Assigned rider picks up and delivers
        mockMvc.perform(post("/api/orders/{id}/status", orderId)
                        .header("Authorization", "Bearer " + riderAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"PICKED_UP\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PICKED_UP"));

        mockMvc.perform(post("/api/orders/{id}/status", orderId)
                        .header("Authorization", "Bearer " + riderAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DELIVERED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DELIVERED"));

        // Terminal state immutable (even for admin)
        mockMvc.perform(post("/api/orders/{id}/status", orderId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CANCELLED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("INVALID_TRANSITION"));

        // 5 history rows: PLACED, ACCEPTED, READY, PICKED_UP, DELIVERED
        Integer historyCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM order_status_history WHERE order_id = ?",
                Integer.class,
                UUID.fromString(orderId)
        );
        assertThat(historyCount).isEqualTo(5);
    }

    @Test
    void serializesCancellationVersusAcceptanceRaceLegally() throws Exception {
        String body = """
                {"restaurant_id": "%s", "total": 200.00}
                """.formatted(restaurantA.id());
        UUID orderId = UUID.fromString(createOrder(customerAToken, "race-cancel-accept", body).get("id").asText());
        jdbcTemplate.update("UPDATE orders SET paid_at = CURRENT_TIMESTAMP WHERE id = ?", orderId);

        AuthenticatedActor custActor = new AuthenticatedActor(customerA.id(), ActorRole.CUSTOMER, customerA.displayName(), null);
        AuthenticatedActor restActor = new AuthenticatedActor(restaurantA.id(), ActorRole.RESTAURANT, restaurantA.displayName(), null);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> cancelFuture = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                try {
                    return orderService.updateStatus(custActor, orderId, new UpdateOrderStatusRequest("CANCELLED", "changed mind")).status();
                } catch (Exception ex) {
                    return "ERR:" + ex.getMessage();
                }
            });
            Future<String> acceptFuture = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                try {
                    return orderService.updateStatus(restActor, orderId, new UpdateOrderStatusRequest("ACCEPTED", null)).status();
                } catch (Exception ex) {
                    return "ERR:" + ex.getMessage();
                }
            });

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            String cancelRes = cancelFuture.get(10, TimeUnit.SECONDS);
            String acceptRes = acceptFuture.get(10, TimeUnit.SECONDS);

            // Both operations can legally succeed only in order ACCEPTED -> CANCELLED;
            // if CANCELLED won first, ACCEPTED must fail with conflict.
            String finalStatus = jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId);
            List<String> transitions = jdbcTemplate.queryForList(
                    "SELECT new_status FROM order_status_history WHERE order_id = ? ORDER BY order_version ASC",
                    String.class,
                    orderId
            );

            assertThat(List.of(
                    List.of("PLACED", "CANCELLED"),
                    List.of("PLACED", "ACCEPTED", "CANCELLED")
            )).contains(transitions);
            assertThat(finalStatus).isEqualTo("CANCELLED");
            assertThat(cancelRes).isEqualTo("CANCELLED");
            if (transitions.size() == 2) {
                assertThat(acceptRes).startsWith("ERR:");
            } else {
                assertThat(acceptRes).isEqualTo("ACCEPTED");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private JsonNode createOrder(String token, String idempotencyKey, String body) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }
}
