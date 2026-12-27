package com.tomato.live.tracking;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.SharedContainers;
import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.actor.service.ActorProvisioningService;
import com.tomato.live.actor.service.ActorProvisioningService.ProvisionedActor;
import com.tomato.live.actor.service.ActorProvisioningService.ProvisionedBatch;
import com.tomato.live.auth.model.AuthenticatedActor;
import com.tomato.live.auth.service.JwtTokenService;
import com.tomato.live.dispatch.model.DispatchJob;
import com.tomato.live.dispatch.model.RiderOffer;
import com.tomato.live.dispatch.repository.OfferRepository;
import com.tomato.live.dispatch.service.DispatchService;
import com.tomato.live.dispatch.service.OfferAcceptanceService;
import com.tomato.live.order.dto.CreateOrderRequest;
import com.tomato.live.order.dto.LocationDto;
import com.tomato.live.order.dto.OrderResponse;
import com.tomato.live.order.dto.UpdateOrderStatusRequest;
import com.tomato.live.order.model.Order;
import com.tomato.live.order.repository.OrderRepository;
import com.tomato.live.order.service.OrderService;
import com.tomato.live.rider.service.RiderLocationService;
import com.tomato.live.tracking.dto.TrackingSnapshot;
import com.tomato.live.tracking.service.EtaService;
import com.tomato.live.tracking.service.TrackingService;
import com.tomato.live.tracking.service.TrackingSnapshotService;
import com.tomato.live.tracking.service.TrackingSubscriptionRegistry;
import com.tomato.live.tracking.service.TrackingSubscriptionRegistry.TrackingSubscriber;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Real embedded-HTTP streaming SSE integration tests against PostgreSQL 16.8
 * and Redis 7.4.2 Testcontainers. Uses java.net.http.HttpClient (never MockMvc).
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "tomato.eval.enabled=true",
                "tomato.dispatch.enabled=false",
                "tomato.rider.cleanup-enabled=false",
                "tomato.tracking.scheduler-enabled=false",
                "spring.datasource.hikari.maximum-pool-size=16",
                "spring.datasource.hikari.connection-timeout=15000"
        }
)
class TrackingSseIT {

    private static final double REST_LAT = 16.5062;
    private static final double REST_LNG = 80.6480;
    private static final double KM_PER_LAT_DEG = 111.19492664455873;
    private static final double DEST_LAT = REST_LAT + (3.0 / KM_PER_LAT_DEG);
    private static final double DEST_LNG = REST_LNG;

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        SharedContainers.registerProperties(registry);
    }

    @LocalServerPort private int port;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private StringRedisTemplate redisTemplate;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ActorProvisioningService actorProvisioningService;
    @Autowired private JwtTokenService jwtTokenService;
    @Autowired private OrderService orderService;
    @Autowired private OrderRepository orderRepository;
    @Autowired private RiderLocationService riderLocationService;
    @Autowired private DispatchService dispatchService;
    @Autowired private OfferRepository offerRepository;
    @Autowired private OfferAcceptanceService offerAcceptanceService;
    @Autowired private TrackingService trackingService;
    @Autowired private TrackingSubscriptionRegistry registry;
    @Autowired private EtaService etaService;
    @Autowired private TransactionTemplate transactionTemplate;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final List<SseStream> openStreams = new java.util.concurrent.CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        SharedContainers.resetDatabase(jdbcTemplate);
        SharedContainers.resetRedis(redisTemplate);
        for (TrackingSubscriber sub : registry.allSubscribers()) {
            registry.closeSubscriber(sub);
        }
    }

    @AfterEach
    void tearDown() {
        for (SseStream stream : openStreams) {
            stream.close();
        }
        openStreams.clear();
        waitUntilRegistryEmpty();
    }

    @Test
    void enforcesAuthAndOwnershipBeforeOpeningStream() throws Exception {
        ProvisionedBatch batch = provision(1, 1, 2, 1);
        ProvisionedActor rider = batch.riders().getFirst();
        ProvisionedActor rest = batch.restaurants().getFirst();
        ProvisionedActor cust1 = batch.customers().get(0);
        ProvisionedActor cust2 = batch.customers().get(1);

        OrderResponse order = createOrder(cust1.id(), rest.id());
        String url = trackUrl(order.id());

        // Anonymous -> 401 JSON envelope
        HttpResponse<String> anon = getRaw(url, null);
        assertThat(anon.statusCode()).isEqualTo(401);
        assertErrorEnvelope(anon.body(), "UNAUTHORIZED");

        // Invalid JWT -> 401 JSON envelope
        HttpResponse<String> badJwt = getRaw(url, "not-a-valid-jwt");
        assertThat(badJwt.statusCode()).isEqualTo(401);
        assertErrorEnvelope(badJwt.body(), "UNAUTHORIZED");

        // Other customer -> 404 ORDER_NOT_FOUND
        HttpResponse<String> otherCust = getRaw(url, token(cust2.id(), ActorRole.CUSTOMER));
        assertThat(otherCust.statusCode()).isEqualTo(404);
        assertErrorEnvelope(otherCust.body(), "ORDER_NOT_FOUND");

        // Rider -> 403 FORBIDDEN
        HttpResponse<String> riderResp = getRaw(url, token(rider.id(), ActorRole.RIDER));
        assertThat(riderResp.statusCode()).isEqualTo(403);
        assertErrorEnvelope(riderResp.body(), "FORBIDDEN");

        // Restaurant -> 403 FORBIDDEN
        HttpResponse<String> restResp = getRaw(url, token(rest.id(), ActorRole.RESTAURANT));
        assertThat(restResp.statusCode()).isEqualTo(403);
        assertErrorEnvelope(restResp.body(), "FORBIDDEN");

        // Non-existent order for valid customer -> 404
        HttpResponse<String> missing = getRaw(trackUrl(UUID.randomUUID().toString()), token(cust1.id(), ActorRole.CUSTOMER));
        assertThat(missing.statusCode()).isEqualTo(404);
        assertErrorEnvelope(missing.body(), "ORDER_NOT_FOUND");

        assertThat(registry.totalSubscriberCount()).isZero();
    }

    @Test
    void streamsFullLifecycleWithDynamicEtaAndCompletesOnDelivery() throws Exception {
        ProvisionedBatch batch = provision(1, 1, 1, 1);
        ProvisionedActor rider = batch.riders().getFirst();
        ProvisionedActor rest = batch.restaurants().getFirst();
        ProvisionedActor cust = batch.customers().getFirst();
        String custToken = token(cust.id(), ActorRole.CUSTOMER);

        // Position restaurant at known coordinates so ETA math is deterministic.
        setRestaurantCoords(rest.id(), REST_LAT, REST_LNG);
        OrderResponse created = createOrder(cust.id(), rest.id());
        UUID orderId = UUID.fromString(created.id());

        try (SseStream stream = openStream(trackUrl(created.id()), custToken)) {
            assertThat(stream.response.statusCode()).isEqualTo(200);
            assertThat(stream.response.headers().firstValue("Content-Type").orElse(""))
                    .contains("text/event-stream");
            assertThat(stream.response.headers().firstValue("Cache-Control").orElse(""))
                    .contains("no-cache");
            assertThat(stream.response.headers().firstValue("X-Accel-Buffering").orElse(""))
                    .isEqualTo("no");

            // 1. Immediate unassigned PLACED snapshot
            SseEvent init = stream.awaitEvent(5);
            assertThat(init.name()).isEqualTo("snapshot");
            JsonNode initJson = json(init.data());
            assertThat(initJson.get("order_id").asText()).isEqualTo(created.id());
            assertThat(initJson.get("status").asText()).isEqualTo("PLACED");
            assertThat(initJson.get("rider_id").isNull()).isTrue();
            assertThat(initJson.get("rider_location").isNull()).isTrue();
            assertThat(initJson.get("eta_available").asBoolean()).isFalse();
            assertThat(initJson.get("eta_unavailable_reason").asText()).isEqualTo("ORDER_NOT_ACCEPTED");

            // 2. Heartbeat comment reaches wire
            trackingService.sendHeartbeats();
            assertThat(stream.awaitHeartbeat(5)).isTrue();

            // 3. Pay + restaurant ACCEPTED
            markPaid(orderId);
            updateStatus(orderId, rest.id(), ActorRole.RESTAURANT, "ACCEPTED", null);
            SseEvent accepted = stream.awaitEvent(5);
            assertThat(accepted.name()).isEqualTo("status");
            assertThat(json(accepted.data()).get("status").asText()).isEqualTo("ACCEPTED");
            assertThat(json(accepted.data()).get("eta_unavailable_reason").asText()).isEqualTo("PREPARING");

            // 4. Restaurant READY (still unassigned)
            updateStatus(orderId, rest.id(), ActorRole.RESTAURANT, "READY", null);
            SseEvent ready = stream.awaitEvent(5);
            assertThat(ready.name()).isEqualTo("status");
            assertThat(json(ready.data()).get("status").asText()).isEqualTo("READY");
            assertThat(json(ready.data()).get("eta_unavailable_reason").asText()).isEqualTo("AWAITING_RIDER");

            // 5. Rider online 1 km south of restaurant -> dispatch offers -> rider accepts -> rider_assigned
            riderLocationService.recordLocation(rider.id(), REST_LAT - (1.0 / KM_PER_LAT_DEG), REST_LNG);
            RiderOffer firstOffer = awaitActiveOffer(rider.id(), orderId);
            offerAcceptanceService.acceptOffer(actor(rider.id(), ActorRole.RIDER), rider.id(), firstOffer.id());

            SseEvent assigned = stream.awaitEvent(5);
            assertThat(assigned.name()).isEqualTo("rider_assigned");
            JsonNode assignedJson = json(assigned.data());
            assertThat(assignedJson.get("rider_id").asText()).isEqualTo(rider.id().toString());
            assertThat(assignedJson.get("rider_online").asBoolean()).isTrue();
            assertThat(assignedJson.get("eta_available").asBoolean()).isTrue();
            long assignedEta = assignedJson.get("eta_seconds").asLong();
            assertThat(assignedEta).isBetween(790L, 830L);

            // 6. Rider moves closer to restaurant -> location event with lower ETA
            riderLocationService.recordLocation(rider.id(), REST_LAT, REST_LNG);
            SseEvent moved = stream.awaitEvent(5);
            assertThat(moved.name()).isEqualTo("location");
            JsonNode movedJson = json(moved.data());
            long movedEta = movedJson.get("eta_seconds").asLong();
            assertThat(movedEta).isLessThan(assignedEta);

            // 7. Rider picks up -> handling allowance removed, ETA drops immediately
            updateStatus(orderId, rider.id(), ActorRole.RIDER, "PICKED_UP", null);
            SseEvent picked = stream.awaitEvent(5);
            assertThat(picked.name()).isEqualTo("status");
            JsonNode pickedJson = json(picked.data());
            assertThat(pickedJson.get("status").asText()).isEqualTo("PICKED_UP");
            long pickedEta = pickedJson.get("eta_seconds").asLong();
            assertThat(pickedEta).isBetween(525L, 555L);
            assertThat(pickedEta).isLessThan(movedEta);

            // 8. GET /api/orders/{id} also exposes matching ETA
            HttpResponse<String> orderGet = getJson("http://127.0.0.1:" + port + "/api/orders/" + created.id(), custToken);
            assertThat(orderGet.statusCode()).isEqualTo(200);
            JsonNode orderJson = json(orderGet.body());
            assertThat(orderJson.get("eta_available").asBoolean()).isTrue();
            assertThat(orderJson.get("eta_seconds").asLong()).isBetween(525L, 555L);

            // 9. Rider moves halfway to customer -> ETA shrinks further
            riderLocationService.recordLocation(rider.id(), REST_LAT + (1.5 / KM_PER_LAT_DEG), REST_LNG);
            SseEvent enRoute = stream.awaitEvent(5);
            assertThat(enRoute.name()).isEqualTo("location");
            assertThat(json(enRoute.data()).get("eta_seconds").asLong()).isLessThan(pickedEta);

            // 10. Rider delivers -> terminal delivered event + server closes stream + hides live rider location
            updateStatus(orderId, rider.id(), ActorRole.RIDER, "DELIVERED", null);
            SseEvent delivered = stream.awaitEvent(5);
            assertThat(delivered.name()).isEqualTo("delivered");
            JsonNode deliveredJson = json(delivered.data());
            assertThat(deliveredJson.get("status").asText()).isEqualTo("DELIVERED");
            assertThat(deliveredJson.get("rider_location").isNull()).isTrue();
            assertThat(deliveredJson.get("eta_seconds").asLong()).isZero();
            assertThat(stream.awaitClosed(5)).isTrue();
        }

        // 11. Reconnect after delivery emits DELIVERED snapshot with rider_location=null and completes
        try (SseStream reconnect = openStream(trackUrl(created.id()), custToken)) {
            SseEvent snap = reconnect.awaitEvent(5);
            assertThat(snap.name()).isEqualTo("snapshot");
            JsonNode snapJson = json(snap.data());
            assertThat(snapJson.get("status").asText()).isEqualTo("DELIVERED");
            assertThat(snapJson.get("rider_location").isNull()).isTrue();
            assertThat(reconnect.awaitClosed(5)).isTrue();
        }

        waitUntilRegistryEmpty();
    }

    @Test
    void streamsCancelledTerminalEventAndClosesCleanly() throws Exception {
        ProvisionedBatch batch = provision(0, 1, 1, 1);
        ProvisionedActor rest = batch.restaurants().getFirst();
        ProvisionedActor cust = batch.customers().getFirst();
        OrderResponse created = createOrder(cust.id(), rest.id());
        UUID orderId = UUID.fromString(created.id());

        try (SseStream stream = openStream(trackUrl(created.id()), token(cust.id(), ActorRole.CUSTOMER))) {
            assertThat(stream.awaitEvent(5).name()).isEqualTo("snapshot");
            updateStatus(orderId, cust.id(), ActorRole.CUSTOMER, "CANCELLED", "Changed mind");
            SseEvent cancelled = stream.awaitEvent(5);
            assertThat(cancelled.name()).isEqualTo("cancelled");
            assertThat(json(cancelled.data()).get("status").asText()).isEqualTo("CANCELLED");
            assertThat(stream.awaitClosed(5)).isTrue();
        }
        waitUntilRegistryEmpty();
    }

    @Test
    void emitsOfflineOnceAndOnlineRecoveryWhenFreshPingArrives() throws Exception {
        ProvisionedBatch batch = provision(1, 1, 1, 1);
        ProvisionedActor rider = batch.riders().getFirst();
        ProvisionedActor rest = batch.restaurants().getFirst();
        ProvisionedActor cust = batch.customers().getFirst();
        setRestaurantCoords(rest.id(), REST_LAT, REST_LNG);

        OrderResponse created = createOrder(cust.id(), rest.id());
        UUID orderId = UUID.fromString(created.id());
        assignRider(orderId, rest.id(), rider.id());

        try (SseStream stream = openStream(trackUrl(created.id()), token(cust.id(), ActorRole.CUSTOMER))) {
            SseEvent init = stream.awaitEvent(5);
            assertThat(init.name()).isEqualTo("snapshot");
            assertThat(json(init.data()).get("rider_online").asBoolean()).isTrue();

            // Force rider last_seen 90 seconds in the past in Redis sorted set.
            long staleMs = Instant.now().minusSeconds(90).toEpochMilli();
            redisTemplate.opsForZSet().add("tomato:riders:last_seen", rider.id().toString(), staleMs);

            trackingService.reconcileActiveSubscriptions();
            SseEvent offline = stream.awaitEvent(5);
            assertThat(offline.name()).isEqualTo("rider_offline");
            JsonNode offJson = json(offline.data());
            assertThat(offJson.get("rider_online").asBoolean()).isFalse();
            assertThat(offJson.get("location_stale").asBoolean()).isTrue();
            assertThat(offJson.get("eta_available").asBoolean()).isFalse();
            assertThat(offJson.get("eta_unavailable_reason").asText()).isEqualTo("RIDER_LOCATION_STALE");

            // Running reconcile again must NOT duplicate rider_offline.
            trackingService.reconcileActiveSubscriptions();
            assertThat(stream.pollEvent(400)).isNull();

            // Fresh ping triggers rider_online recovery.
            riderLocationService.recordLocation(rider.id(), REST_LAT, REST_LNG);
            SseEvent online = stream.awaitEvent(5);
            assertThat(online.name()).isEqualTo("rider_online");
            JsonNode onJson = json(online.data());
            assertThat(onJson.get("rider_online").asBoolean()).isTrue();
            assertThat(onJson.get("eta_available").asBoolean()).isTrue();
        }
        waitUntilRegistryEmpty();
    }

    @Test
    void supportsMultipleTabsAndIsolatesSingleRiderCarryingTwoOrders() throws Exception {
        ProvisionedBatch batch = provision(1, 1, 2, 2);
        ProvisionedActor rider = batch.riders().getFirst();
        ProvisionedActor rest = batch.restaurants().getFirst();
        ProvisionedActor cust1 = batch.customers().get(0);
        ProvisionedActor cust2 = batch.customers().get(1);
        setRestaurantCoords(rest.id(), REST_LAT, REST_LNG);

        OrderResponse o1 = createOrder(cust1.id(), rest.id());
        OrderResponse o2 = createOrder(cust2.id(), rest.id());
        UUID orderId1 = UUID.fromString(o1.id());
        UUID orderId2 = UUID.fromString(o2.id());

        assignRider(orderId1, rest.id(), rider.id());
        assignRider(orderId2, rest.id(), rider.id());

        String t1 = token(cust1.id(), ActorRole.CUSTOMER);
        String t2 = token(cust2.id(), ActorRole.CUSTOMER);

        try (SseStream tabA = openStream(trackUrl(o1.id()), t1);
             SseStream tabB = openStream(trackUrl(o1.id()), t1);
             SseStream stream2 = openStream(trackUrl(o2.id()), t2)) {

            assertThat(tabA.awaitEvent(5).name()).isEqualTo("snapshot");
            assertThat(tabB.awaitEvent(5).name()).isEqualTo("snapshot");
            assertThat(stream2.awaitEvent(5).name()).isEqualTo("snapshot");

            // Closing tabA leaves tabB and stream2 alive; heartbeat detects closed TCP socket.
            tabA.close();
            awaitCondition(() -> {
                trackingService.sendHeartbeats();
                return registry.totalSubscriberCount() == 2;
            }, 3000);

            // Ping updates BOTH orders.
            riderLocationService.recordLocation(rider.id(), REST_LAT + 0.001, REST_LNG);
            assertThat(json(tabB.awaitEvent(5).data()).get("order_id").asText()).isEqualTo(o1.id());
            assertThat(json(stream2.awaitEvent(5).data()).get("order_id").asText()).isEqualTo(o2.id());

            // Pick up & deliver order 1 -> tabB terminates, stream2 keeps receiving pings!
            updateStatus(orderId1, rider.id(), ActorRole.RIDER, "PICKED_UP", null);
            assertThat(tabB.awaitEvent(5).name()).isEqualTo("status");
            updateStatus(orderId1, rider.id(), ActorRole.RIDER, "DELIVERED", null);
            assertThat(tabB.awaitEvent(5).name()).isEqualTo("delivered");
            assertThat(tabB.awaitClosed(5)).isTrue();

            assertThat(stream2.pollEvent(300)).isNull(); // no order1 leakage into order2!
            riderLocationService.recordLocation(rider.id(), REST_LAT + 0.002, REST_LNG);
            SseEvent s2Loc = stream2.awaitEvent(5);
            assertThat(s2Loc.name()).isEqualTo("location");
            assertThat(json(s2Loc.data()).get("order_id").asText()).isEqualTo(o2.id());
        }
        waitUntilRegistryEmpty();
    }

    @Test
    void closesStreamOnJwtExpiryTimeoutAndOnActorDeactivation() throws Exception {
        ProvisionedBatch batch = provision(0, 1, 1, 1);
        ProvisionedActor rest = batch.restaurants().getFirst();
        ProvisionedActor cust = batch.customers().getFirst();
        OrderResponse created = createOrder(cust.id(), rest.id());

        // Short-lived JWT (2 seconds) proves effectiveTimeoutMs = min(sseTimeoutMs, remainingJwtMs).
        String shortJwt = jwtTokenService.issueToken(cust.id(), ActorRole.CUSTOMER, 2).token();
        try (SseStream stream = openStream(trackUrl(created.id()), shortJwt)) {
            assertThat(stream.awaitEvent(5).name()).isEqualTo("snapshot");
            assertThat(stream.awaitClosed(6)).isTrue();
        }
        waitUntilRegistryEmpty();

        // Deactivating customer triggers reconcileActiveSubscriptions() to close the stream.
        String longJwt = token(cust.id(), ActorRole.CUSTOMER);
        try (SseStream stream = openStream(trackUrl(created.id()), longJwt)) {
            assertThat(stream.awaitEvent(5).name()).isEqualTo("snapshot");
            jdbcTemplate.update("UPDATE actors SET is_active = false WHERE id = ?", cust.id());
            trackingService.reconcileActiveSubscriptions();
            assertThat(stream.awaitClosed(5)).isTrue();
        }
        waitUntilRegistryEmpty();
    }

    @Test
    void raceSafeInitializationBuffersConcurrentAssignmentEvent() throws Exception {
        ProvisionedBatch batch = provision(1, 1, 1, 1);
        ProvisionedActor rider = batch.riders().getFirst();
        ProvisionedActor rest = batch.restaurants().getFirst();
        ProvisionedActor cust = batch.customers().getFirst();
        setRestaurantCoords(rest.id(), REST_LAT, REST_LNG);

        OrderResponse created = createOrder(cust.id(), rest.id());
        UUID orderId = UUID.fromString(created.id());
        markPaid(orderId);
        updateStatus(orderId, rest.id(), ActorRole.RESTAURANT, "ACCEPTED", null);
        updateStatus(orderId, rest.id(), ActorRole.RESTAURANT, "READY", null);
        riderLocationService.recordLocation(rider.id(), REST_LAT, REST_LNG);

        // Fire subscription and dispatch/accept concurrently; customer must see assigned rider.
        try (SseStream stream = openStream(trackUrl(created.id()), token(cust.id(), ActorRole.CUSTOMER))) {
            assertThat(stream.awaitEvent(5).name()).isEqualTo("snapshot");

            ExecutorService pool = Executors.newSingleThreadExecutor();
            try {
                Future<?> assignTask = pool.submit(() -> {
                    RiderOffer offer = awaitActiveOffer(rider.id(), orderId);
                    offerAcceptanceService.acceptOffer(actor(rider.id(), ActorRole.RIDER), rider.id(), offer.id());
                });
                SseEvent assigned = stream.awaitEvent(5);
                assertThat(assigned.name()).isEqualTo("rider_assigned");
                assertThat(json(assigned.data()).get("rider_id").asText()).isEqualTo(rider.id().toString());
                assignTask.get(5, TimeUnit.SECONDS);
            } finally {
                pool.shutdownNow();
            }
        }
        waitUntilRegistryEmpty();
    }

    @Test
    void rolledBackOrderUpdateEmitsNoTrackingEvent() throws Exception {
        ProvisionedBatch batch = provision(0, 1, 1, 1);
        ProvisionedActor rest = batch.restaurants().getFirst();
        ProvisionedActor cust = batch.customers().getFirst();
        OrderResponse created = createOrder(cust.id(), rest.id());
        UUID orderId = UUID.fromString(created.id());

        try (SseStream stream = openStream(trackUrl(created.id()), token(cust.id(), ActorRole.CUSTOMER))) {
            assertThat(stream.awaitEvent(5).name()).isEqualTo("snapshot");
            markPaid(orderId);

            // Force rollback after calling updateStatus inside an outer transaction.
            try {
                transactionTemplate.executeWithoutResult(status -> {
                    updateStatus(orderId, rest.id(), ActorRole.RESTAURANT, "ACCEPTED", null);
                    status.setRollbackOnly();
                });
            } catch (Exception ignored) {
            }

            assertThat(stream.pollEvent(500)).isNull();
            assertThat(orderRepository.findById(orderId).orElseThrow().status().name()).isEqualTo("PLACED");
        }
        waitUntilRegistryEmpty();
    }

    @Test
    void redisFailureProducesUnavailableEtaInsteadOfFabricating() {
        RiderLocationService failingStore = new RiderLocationService(null, null, null) {
            @Override
            public java.util.Optional<com.tomato.live.rider.model.RiderLocationSnapshot> getLatestRiderLocation(UUID riderId) {
                throw new com.tomato.live.common.error.ApiException(
                        org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "REDIS_UNAVAILABLE", "Redis down");
            }
        };
        TrackingSnapshotService resilient = new TrackingSnapshotService(failingStore, etaService);
        Order order = new Order(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                com.tomato.live.order.model.OrderStatus.PICKED_UP, new BigDecimal("100.00"),
                Instant.now(), REST_LAT, REST_LNG, DEST_LAT, DEST_LNG,
                Instant.now(), Instant.now(), Instant.now(), Instant.now(), Instant.now(),
                null, null, null, 4L
        );
        TrackingSnapshot snap = resilient.buildSnapshot(order, Instant.now());
        assertThat(snap.rider_location()).isNull();
        assertThat(snap.rider_online()).isNull();
        assertThat(snap.eta_available()).isFalse();
        assertThat(snap.eta_seconds()).isNull();
        assertThat(snap.eta_unavailable_reason()).isEqualTo("LOCATION_UNAVAILABLE");
    }

    @Test
    void closedSubscriberDoesNotBlockHealthySubscriber() throws Exception {
        ProvisionedBatch batch = provision(1, 1, 1, 1);
        ProvisionedActor rider = batch.riders().getFirst();
        ProvisionedActor rest = batch.restaurants().getFirst();
        ProvisionedActor cust = batch.customers().getFirst();
        setRestaurantCoords(rest.id(), REST_LAT, REST_LNG);
        OrderResponse created = createOrder(cust.id(), rest.id());
        UUID orderId = UUID.fromString(created.id());
        assignRider(orderId, rest.id(), rider.id());
        String custToken = token(cust.id(), ActorRole.CUSTOMER);

        SseStream doomed = openStream(trackUrl(created.id()), custToken);
        SseStream healthy = openStream(trackUrl(created.id()), custToken);
        assertThat(doomed.awaitEvent(5).name()).isEqualTo("snapshot");
        assertThat(healthy.awaitEvent(5).name()).isEqualTo("snapshot");

        doomed.close();
        riderLocationService.recordLocation(rider.id(), REST_LAT + 0.001, REST_LNG);
        SseEvent loc = healthy.awaitEvent(5);
        assertThat(loc.name()).isEqualTo("location");
        assertThat(json(loc.data()).get("order_id").asText()).isEqualTo(created.id());
        healthy.close();
        waitUntilRegistryEmpty();
    }

    // --- Helpers ---

    private ProvisionedBatch provision(int riders, int restaurants, int customers, int riderCapacity) {
        return actorProvisioningService.provisionEvaluationBatch(
                riders, restaurants, customers, REST_LAT, REST_LNG, riderCapacity);
    }

    private void setRestaurantCoords(UUID restaurantId, double lat, double lng) {
        jdbcTemplate.update(
                "UPDATE restaurant_profiles SET latitude = ?, longitude = ? WHERE actor_id = ?",
                BigDecimal.valueOf(lat), BigDecimal.valueOf(lng), restaurantId);
    }

    private AuthenticatedActor actor(UUID id, ActorRole role) {
        return new AuthenticatedActor(id, role, "test-" + role.name().toLowerCase(), role == ActorRole.RIDER ? 2 : null);
    }

    private OrderResponse createOrder(UUID customerId, UUID restaurantId) {
        return orderService.createOrder(
                actor(customerId, ActorRole.CUSTOMER),
                UUID.randomUUID().toString(),
                new CreateOrderRequest(restaurantId.toString(), new BigDecimal("250.00"),
                        new LocationDto(DEST_LAT, DEST_LNG))
        );
    }

    private void markPaid(UUID orderId) {
        jdbcTemplate.update("UPDATE orders SET paid_at = clock_timestamp() WHERE id = ?", orderId);
    }

    private void updateStatus(UUID orderId, UUID actorId, ActorRole role, String status, String reason) {
        orderService.updateStatus(
                actor(actorId, role),
                orderId,
                new UpdateOrderStatusRequest(status, reason)
        );
    }

    private void processDueJobs() {
        List<DispatchJob> jobs = dispatchService.claimDueJobs(10);
        for (DispatchJob job : jobs) {
            dispatchService.processClaimedJob(job);
        }
    }

    private RiderOffer awaitActiveOffer(UUID riderId, UUID orderId) {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            processDueJobs();
            List<RiderOffer> offers = offerRepository.findActiveOffersForRider(riderId);
            for (RiderOffer offer : offers) {
                if (offer.orderId().equals(orderId)) {
                    return offer;
                }
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw new AssertionError(
                "No active offer for rider=" + riderId + " order=" + orderId
                        + " jobs=" + jdbcTemplate.queryForList("SELECT order_id, status, last_error_code FROM dispatch_jobs WHERE order_id = ?", orderId)
                        + " all_offers=" + jdbcTemplate.queryForList("SELECT id, order_id, rider_id, status FROM rider_offers WHERE order_id = ?", orderId)
                        + " geo_score=" + redisTemplate.opsForZSet().score("tomato:riders:last_seen", riderId.toString())
        );
    }

    private void assignRider(UUID orderId, UUID restaurantId, UUID riderId) {
        markPaid(orderId);
        updateStatus(orderId, restaurantId, ActorRole.RESTAURANT, "ACCEPTED", null);
        updateStatus(orderId, restaurantId, ActorRole.RESTAURANT, "READY", null);
        riderLocationService.recordLocation(riderId, REST_LAT, REST_LNG);
        RiderOffer offer = awaitActiveOffer(riderId, orderId);
        offerAcceptanceService.acceptOffer(actor(riderId, ActorRole.RIDER), riderId, offer.id());
    }

    private String token(UUID actorId, ActorRole role) {
        return jwtTokenService.issueToken(actorId, role);
    }

    private String trackUrl(String orderId) {
        return "http://127.0.0.1:" + port + "/api/orders/" + orderId + "/track";
    }

    private HttpResponse<String> getRaw(String url, String bearer) throws Exception {
        return sendGet(url, bearer, "text/event-stream");
    }

    private HttpResponse<String> getJson(String url, String bearer) throws Exception {
        return sendGet(url, bearer, "application/json");
    }

    private HttpResponse<String> sendGet(String url, String bearer, String accept) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url))
                .header("Accept", accept)
                .timeout(Duration.ofSeconds(5))
                .GET();
        if (bearer != null) {
            req.header("Authorization", "Bearer " + bearer);
        }
        return httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private void assertErrorEnvelope(String body, String expectedCode) throws Exception {
        JsonNode root = objectMapper.readTree(body);
        assertThat(root.has("error")).isTrue();
        assertThat(root.get("error").get("code").asText()).isEqualTo(expectedCode);
        assertThat(root.get("error").get("request_id").asText()).isNotBlank();
    }

    private JsonNode json(String data) throws Exception {
        return objectMapper.readTree(data);
    }

    private SseStream openStream(String url, String bearer) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .header("Accept", "text/event-stream")
                .header("Authorization", "Bearer " + bearer)
                .GET()
                .build();
        HttpResponse<InputStream> response = httpClient.send(req, HttpResponse.BodyHandlers.ofInputStream());
        SseStream stream = new SseStream(response);
        openStreams.add(stream);
        return stream;
    }

    private void waitUntilRegistryEmpty() {
        awaitCondition(() -> {
            if (registry.totalSubscriberCount() > 0) {
                trackingService.sendHeartbeats();
            }
            return registry.totalSubscriberCount() == 0
                    && registry.activeOrderCount() == 0
                    && registry.activeRiderMappingCount() == 0;
        }, 5000);
        assertThat(registry.totalSubscriberCount()).isZero();
        assertThat(registry.activeOrderCount()).isZero();
        assertThat(registry.activeRiderMappingCount()).isZero();
    }

    private void awaitCondition(java.util.function.BooleanSupplier condition, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    record SseEvent(String name, String id, String data) {
    }

    private static final class SseStream implements Closeable {
        final HttpResponse<InputStream> response;
        private final InputStream inputStream;
        private final BlockingQueue<SseEvent> events = new LinkedBlockingQueue<>();
        private final CountDownLatch heartbeatLatch = new CountDownLatch(1);
        private final CountDownLatch closedLatch = new CountDownLatch(1);
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final Thread readerThread;

        SseStream(HttpResponse<InputStream> response) {
            this.response = response;
            this.inputStream = response.body();
            this.readerThread = new Thread(this::readLoop, "sse-it-reader");
            this.readerThread.setDaemon(true);
            this.readerThread.start();
        }

        private void readLoop() {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
                String eventName = "message";
                String eventId = null;
                StringBuilder data = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty()) {
                        if (data.length() > 0) {
                            events.offer(new SseEvent(eventName, eventId, data.toString()));
                            eventName = "message";
                            eventId = null;
                            data.setLength(0);
                        }
                    } else if (line.startsWith(":")) {
                        if (line.contains("heartbeat")) {
                            heartbeatLatch.countDown();
                        }
                    } else if (line.startsWith("event:")) {
                        eventName = line.substring(6).trim();
                    } else if (line.startsWith("id:")) {
                        eventId = line.substring(3).trim();
                    } else if (line.startsWith("data:")) {
                        if (data.length() > 0) {
                            data.append('\n');
                        }
                        data.append(line.substring(5).trim());
                    }
                }
            } catch (IOException ignored) {
                // Closed by client or server.
            } finally {
                closed.set(true);
                closedLatch.countDown();
            }
        }

        SseEvent awaitEvent(long seconds) throws InterruptedException {
            SseEvent ev = events.poll(seconds, TimeUnit.SECONDS);
            assertThat(ev).as("Expected SSE event within %ds", seconds).isNotNull();
            return ev;
        }

        SseEvent pollEvent(long millis) throws InterruptedException {
            return events.poll(millis, TimeUnit.MILLISECONDS);
        }

        boolean awaitHeartbeat(long seconds) throws InterruptedException {
            return heartbeatLatch.await(seconds, TimeUnit.SECONDS);
        }

        boolean awaitClosed(long seconds) throws InterruptedException {
            return closedLatch.await(seconds, TimeUnit.SECONDS);
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                try {
                    inputStream.close();
                } catch (IOException ignored) {
                }
                readerThread.interrupt();
            }
        }
    }
}
