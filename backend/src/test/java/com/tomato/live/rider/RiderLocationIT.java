package com.tomato.live.rider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.SharedContainers;
import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.actor.repository.ActorRepository;
import com.tomato.live.actor.service.ActorProvisioningService;
import com.tomato.live.actor.service.ActorProvisioningService.ProvisionedActor;
import com.tomato.live.actor.service.ActorProvisioningService.ProvisionedBatch;
import com.tomato.live.auth.service.JwtTokenService;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.rider.config.RiderLocationProperties;
import com.tomato.live.rider.model.NearbyRider;
import com.tomato.live.rider.model.RiderLocationSnapshot;
import com.tomato.live.rider.model.RiderLocationUpdatedEvent;
import com.tomato.live.rider.service.RiderLocationService;
import com.tomato.live.rider.store.RedisRiderLocationStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "tomato.eval.enabled=true",
        "tomato.rider.cleanup-enabled=false",
        "tomato.dispatch.enabled=false"
})
@AutoConfigureMockMvc
@Import(RiderLocationIT.EventCaptureConfig.class)
class RiderLocationIT {

    @TestConfiguration
    static class EventCaptureConfig {
        @Bean
        EventCapture eventCapture() {
            return new EventCapture();
        }
    }

    static class EventCapture {
        final List<RiderLocationUpdatedEvent> events = new CopyOnWriteArrayList<>();

        @EventListener
        void onLocationUpdated(RiderLocationUpdatedEvent event) {
            events.add(event);
        }

        void clear() {
            events.clear();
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
    private StringRedisTemplate redisTemplate;

    @Autowired
    private ActorRepository actorRepository;

    @Autowired
    private ActorProvisioningService actorProvisioningService;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private RiderLocationService riderLocationService;

    @Autowired
    private RedisRiderLocationStore locationStore;

    @Autowired
    private DefaultRedisScript<Long> updateRiderLocationScript;

    @Autowired
    private DefaultRedisScript<Long> cleanupStaleRiderScript;

    @Autowired
    private RiderLocationProperties properties;

    @Autowired
    private EventCapture eventCapture;

    private ProvisionedActor riderA;
    private ProvisionedActor riderB;
    private ProvisionedActor customer;
    private ProvisionedActor restaurant;
    private ProvisionedActor admin;

    private String riderAToken;
    private String riderBToken;
    private String customerToken;
    private String restaurantToken;
    private String adminToken;

    @BeforeEach
    void setUp() {
        SharedContainers.resetDatabase(jdbcTemplate);
        SharedContainers.resetRedis(redisTemplate);
        eventCapture.clear();

        ProvisionedBatch batch = actorProvisioningService.provisionEvaluationBatch(2, 1, 1, 16.5062, 80.6480, 2);
        riderA = batch.riders().get(0);
        riderB = batch.riders().get(1);
        restaurant = batch.restaurants().get(0);
        customer = batch.customers().get(0);
        admin = actorProvisioningService.createAdmin("IT-Admin");

        riderAToken = jwtTokenService.issueToken(riderA.id(), ActorRole.RIDER);
        riderBToken = jwtTokenService.issueToken(riderB.id(), ActorRole.RIDER);
        customerToken = jwtTokenService.issueToken(customer.id(), ActorRole.CUSTOMER);
        restaurantToken = jwtTokenService.issueToken(restaurant.id(), ActorRole.RESTAURANT);
        adminToken = jwtTokenService.issueToken(admin.id(), ActorRole.ADMIN);
    }

    @Test
    void enforcesAuthorizationAndCoordinateValidation() throws Exception {
        String valid = "{\"lat\":16.5062,\"lng\":80.6480}";

        // Valid self update succeeds
        mockMvc.perform(post("/api/riders/{id}/location", riderA.id())
                        .header("Authorization", "Bearer " + riderAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(valid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rider_id").value(riderA.id().toString()))
                .andExpect(jsonPath("$.lat").value(16.5062))
                .andExpect(jsonPath("$.lng").value(80.6480))
                .andExpect(jsonPath("$.online").value(true))
                .andExpect(jsonPath("$.updated_at").isString());

        assertThat(eventCapture.events).hasSize(1);
        assertThat(eventCapture.events.get(0).riderId()).isEqualTo(riderA.id());

        // Other rider, customer, restaurant, admin impersonation -> 403 RIDER_ACCESS_DENIED
        for (String token : List.of(riderBToken, customerToken, restaurantToken, adminToken)) {
            mockMvc.perform(post("/api/riders/{id}/location", riderA.id())
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(valid))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code").value("RIDER_ACCESS_DENIED"));
        }

        // Anonymous & invalid JWT -> 401
        mockMvc.perform(post("/api/riders/{id}/location", riderA.id())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(valid))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/riders/{id}/location", riderA.id())
                        .header("Authorization", "Bearer bad.jwt.token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(valid))
                .andExpect(status().isUnauthorized());

        // Invalid coordinates (missing, null, Redis GEO lat bound, lng bound, non-numeric)
        for (String bad : List.of(
                "{\"lat\":16.5}",
                "{\"lng\":80.6}",
                "{\"lat\":null,\"lng\":80.6}",
                "{\"lat\":86.0,\"lng\":80.6}",
                "{\"lat\":16.5,\"lng\":181.0}",
                "{\"lat\":\"north\",\"lng\":80.6}"
        )) {
            mockMvc.perform(post("/api/riders/{id}/location", riderA.id())
                            .header("Authorization", "Bearer " + riderAToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(bad))
                    .andExpect(status().isBadRequest());
        }

        // Disabled rider -> 401
        actorRepository.setActive(riderB.id(), false);
        mockMvc.perform(post("/api/riders/{id}/location", riderB.id())
                        .header("Authorization", "Bearer " + riderBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(valid))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void preservesLongitudeLatitudeOrderAndStableCardinalityAcrossRepeatedAndConcurrentPings() throws Exception {
        double lat = 16.5062;
        double lng = 80.6480;

        for (int i = 0; i < 5; i++) {
            riderLocationService.recordLocation(riderA.id(), lat + i * 0.001, lng + i * 0.001);
        }

        Long geoCard = redisTemplate.opsForZSet().zCard(RedisRiderLocationStore.GEO_KEY);
        assertThat(geoCard).isEqualTo(1L);

        // Verify raw Redis GEO point has longitude in X and latitude in Y (no accidental reversal!)
        List<Point> positions = redisTemplate.opsForGeo().position(RedisRiderLocationStore.GEO_KEY, riderA.id().toString());
        assertThat(positions).isNotNull().hasSize(1);
        assertThat(positions.get(0).getX()).isCloseTo(lng + 0.004, org.assertj.core.data.Offset.offset(0.0005));
        assertThat(positions.get(0).getY()).isCloseTo(lat + 0.004, org.assertj.core.data.Offset.offset(0.0005));

        Optional<RiderLocationSnapshot> latest = riderLocationService.getLatestRiderLocation(riderA.id());
        assertThat(latest).isPresent();
        assertThat(latest.get().lat()).isCloseTo(lat + 0.004, org.assertj.core.data.Offset.offset(0.00001));
        assertThat(latest.get().lng()).isCloseTo(lng + 0.004, org.assertj.core.data.Offset.offset(0.00001));
        assertThat(latest.get().online()).isTrue();

        // Concurrent pings for the same rider keep GEO cardinality == 1 and valid snapshot
        int threads = 12;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                double pLat = lat + (i * 0.0001);
                double pLng = lng + (i * 0.0001);
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    riderLocationService.recordLocation(riderA.id(), pLat, pLng);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(redisTemplate.opsForZSet().zCard(RedisRiderLocationStore.GEO_KEY)).isEqualTo(1L);
        assertThat(riderLocationService.getLatestRiderLocation(riderA.id())).isPresent();
    }

    @Test
    void searchesNearestOnlineRidersSkipsStaleExpandsPagesAndBreaksTiesDeterministically() {
        double centerLat = 16.5062;
        double centerLng = 80.6480;
        // ~111.2m per 0.001 degree of latitude
        UUID rA = UUID.fromString("00000000-0000-0000-0000-000000000001"); // 100m, offline
        UUID rB = UUID.fromString("00000000-0000-0000-0000-000000000002"); // 200m, offline
        UUID rC = UUID.fromString("00000000-0000-0000-0000-000000000003"); // 300m, online
        UUID rD = UUID.fromString("00000000-0000-0000-0000-000000000004"); // 400m, online
        UUID rFar = UUID.fromString("00000000-0000-0000-0000-000000000005"); // >6km, online

        locationStore.updateLocation(rA, centerLat + 0.0009, centerLng);
        locationStore.updateLocation(rB, centerLat + 0.0018, centerLng);
        locationStore.updateLocation(rC, centerLat + 0.0027, centerLng);
        locationStore.updateLocation(rD, centerLat + 0.0036, centerLng);
        locationStore.updateLocation(rFar, centerLat + 0.0600, centerLng);

        long nowMs = locationStore.currentRedisTimeMs();
        redisTemplate.opsForZSet().add(RedisRiderLocationStore.LAST_SEEN_KEY, rA.toString(), nowMs - 60_000L);
        redisTemplate.opsForZSet().add(RedisRiderLocationStore.LAST_SEEN_KEY, rB.toString(), nowMs - 75_000L);

        // Prompt's exact case: limit=1 must skip offline A & B and return online C!
        List<NearbyRider> top1 = riderLocationService.findNearbyOnlineRiders(centerLat, centerLng, 5.0, 1);
        assertThat(top1).hasSize(1);
        assertThat(top1.get(0).riderId()).isEqualTo(rC);
        assertThat(top1.get(0).distanceMeters()).isBetween(250.0, 350.0);

        // Radius excludes rFar (>6km)
        List<NearbyRider> all = riderLocationService.findNearbyOnlineRiders(centerLat, centerLng, 5.0, 10);
        assertThat(all).extracting(NearbyRider::riderId).containsExactly(rC, rD);

        // Deleted snapshot hash excludes rider even if GEO + ZSET exist
        redisTemplate.delete(RedisRiderLocationStore.snapshotKey(rC));
        List<NearbyRider> afterSnapDel = riderLocationService.findNearbyOnlineRiders(centerLat, centerLng, 5.0, 10);
        assertThat(afterSnapDel).extracting(NearbyRider::riderId).containsExactly(rD);

        // Valid rider beyond first search page (30 closer offline riders)
        SharedContainers.resetRedis(redisTemplate);
        long baseNow = locationStore.currentRedisTimeMs();
        for (int i = 1; i <= 30; i++) {
            UUID staleId = UUID.randomUUID();
            locationStore.updateLocation(staleId, centerLat + i * 0.0001, centerLng);
            redisTemplate.opsForZSet().add(RedisRiderLocationStore.LAST_SEEN_KEY, staleId.toString(), baseNow - 65_000L);
        }
        UUID distantOnline = UUID.randomUUID();
        locationStore.updateLocation(distantOnline, centerLat + 0.0200, centerLng); // ~2.2km
        List<NearbyRider> expanded = riderLocationService.findNearbyOnlineRiders(centerLat, centerLng, 5.0, 1);
        assertThat(expanded).hasSize(1);
        assertThat(expanded.get(0).riderId()).isEqualTo(distantOnline);

        // Deterministic UUID tie-break for identical coordinates
        UUID t2 = UUID.fromString("00000000-0000-0000-0000-000000000099");
        UUID t1 = UUID.fromString("00000000-0000-0000-0000-000000000011");
        locationStore.updateLocation(t2, centerLat, centerLng);
        locationStore.updateLocation(t1, centerLat, centerLng);
        List<NearbyRider> ties = riderLocationService.findNearbyOnlineRiders(centerLat, centerLng, 5.0, 2);
        assertThat(ties).extracting(NearbyRider::riderId).containsExactly(t1, t2);
    }

    @Test
    void enforces60SecondOfflineBoundaryAndRaceSafeCleanup() {
        double lat = 16.5062;
        double lng = 80.6480;
        UUID rJustOnline = UUID.randomUUID();
        UUID rExactOffline = UUID.randomUUID();
        UUID rVeryOffline = UUID.randomUUID();

        locationStore.updateLocation(rJustOnline, lat, lng);
        locationStore.updateLocation(rExactOffline, lat, lng);
        locationStore.updateLocation(rVeryOffline, lat, lng);

        long nowMs = locationStore.currentRedisTimeMs();
        redisTemplate.opsForZSet().add(RedisRiderLocationStore.LAST_SEEN_KEY, rJustOnline.toString(), nowMs - 58_000L);
        redisTemplate.opsForZSet().add(RedisRiderLocationStore.LAST_SEEN_KEY, rExactOffline.toString(), nowMs - 60_000L);
        redisTemplate.opsForZSet().add(RedisRiderLocationStore.LAST_SEEN_KEY, rVeryOffline.toString(), nowMs - 90_000L);

        assertThat(riderLocationService.getLatestRiderLocation(rJustOnline).orElseThrow().online()).isTrue();
        assertThat(riderLocationService.getLatestRiderLocation(rExactOffline).orElseThrow().online()).isFalse();
        assertThat(riderLocationService.getLatestRiderLocation(rVeryOffline).orElseThrow().online()).isFalse();

        // Race test: simulate rider refreshing just before cleanup executes Lua removal
        locationStore.updateLocation(rExactOffline, lat + 0.001, lng + 0.001);
        Long raceCleanupResult = redisTemplate.execute(
                cleanupStaleRiderScript,
                List.of(RedisRiderLocationStore.GEO_KEY, RedisRiderLocationStore.LAST_SEEN_KEY, RedisRiderLocationStore.snapshotKey(rExactOffline)),
                rExactOffline.toString(),
                Long.toString(properties.offlineThresholdMillis())
        );
        assertThat(raceCleanupResult).isEqualTo(0L);
        assertThat(riderLocationService.getLatestRiderLocation(rExactOffline).orElseThrow().online()).isTrue();

        // Actual stale cleanup removes ONLY rVeryOffline (rJustOnline stays < 60s)
        int removed = locationStore.cleanupStaleRiders(50);
        assertThat(removed).isEqualTo(1);
        assertThat(redisTemplate.opsForZSet().score(RedisRiderLocationStore.LAST_SEEN_KEY, rVeryOffline.toString())).isNull();
        assertThat(redisTemplate.opsForZSet().score(RedisRiderLocationStore.GEO_KEY, rVeryOffline.toString())).isNull();
        assertThat(redisTemplate.hasKey(RedisRiderLocationStore.snapshotKey(rVeryOffline))).isFalse();

        // New ping restores online presence cleanly
        RiderLocationSnapshot restored = riderLocationService.recordLocation(rVeryOffline, lat, lng);
        assertThat(restored.online()).isTrue();
        assertThat(riderLocationService.getLatestRiderLocation(rVeryOffline).orElseThrow().online()).isTrue();
    }

    @Test
    void seeds100EvalRidersInRedisAndPreservesResponseContract() throws Exception {
        String payload = """
                {
                  "riders": 100,
                  "restaurants": 2,
                  "customers": 2,
                  "near": {"lat": 16.5062, "lng": 80.6480},
                  "rider_capacity": 2
                }
                """;
        MvcResult result = mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.riders.length()").value(100))
                .andExpect(jsonPath("$.riders[0].capacity").value(2))
                .andReturn();

        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(json.fieldNames()).toIterable()
                .containsExactlyInAnyOrder("riders", "restaurants", "customers");

        Long geoCount = redisTemplate.opsForZSet().zCard(RedisRiderLocationStore.GEO_KEY);
        assertThat(geoCount).isEqualTo(100L);

        List<NearbyRider> found = riderLocationService.findNearbyOnlineRiders(16.5062, 80.6480, 5.0, 100);
        assertThat(found).hasSize(100);
    }

    @Test
    void returns503WhenRedisIsUnavailableAndRecoversAfterRestore() {
        // Dedicated Lettuce factory pointed at a closed port -> real connection failure, zero mocks
        LettuceConnectionFactory deadFactory = new LettuceConnectionFactory("127.0.0.1", 1);
        deadFactory.afterPropertiesSet();
        StringRedisTemplate deadTemplate = new StringRedisTemplate(deadFactory);
        RedisRiderLocationStore deadStore = new RedisRiderLocationStore(
                deadTemplate,
                updateRiderLocationScript,
                cleanupStaleRiderScript,
                properties
        );
        try {
            assertThatThrownBy(() -> deadStore.updateLocation(riderA.id(), 16.5062, 80.6480))
                    .isInstanceOf(ApiException.class)
                    .satisfies(ex -> {
                        ApiException api = (ApiException) ex;
                        assertThat(api.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                        assertThat(api.getCode()).isEqualTo("LOCATION_STORE_UNAVAILABLE");
                    });
        } finally {
            deadFactory.destroy();
        }

        // Recovery after Redis flush (simulating Redis restart): next valid ping restores presence
        SharedContainers.resetRedis(redisTemplate);
        assertThat(riderLocationService.getLatestRiderLocation(riderA.id())).isEmpty();
        assertThat(riderLocationService.recordLocation(riderA.id(), 16.5062, 80.6480).online()).isTrue();
        assertThat(riderLocationService.findNearbyOnlineRiders(16.5062, 80.6480, 5.0, 5))
                .extracting(NearbyRider::riderId)
                .containsExactly(riderA.id());
    }
}
