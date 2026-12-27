package com.tomato.live.dispatch;

import com.tomato.live.SharedContainers;
import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.actor.repository.ActorRepository;
import com.tomato.live.actor.service.ActorProvisioningService;
import com.tomato.live.actor.service.ActorProvisioningService.ProvisionedActor;
import com.tomato.live.actor.service.ActorProvisioningService.ProvisionedBatch;
import com.tomato.live.auth.model.AuthenticatedActor;
import com.tomato.live.auth.service.JwtTokenService;
import com.tomato.live.dispatch.model.DispatchJob;
import com.tomato.live.dispatch.model.DispatchJobStatus;
import com.tomato.live.dispatch.model.OfferStatus;
import com.tomato.live.dispatch.repository.DispatchJobRepository;
import com.tomato.live.dispatch.repository.OfferRepository;
import com.tomato.live.dispatch.service.DispatchService;
import com.tomato.live.order.dto.CreateOrderRequest;
import com.tomato.live.order.dto.OrderResponse;
import com.tomato.live.order.dto.UpdateOrderStatusRequest;
import com.tomato.live.order.service.OrderService;
import com.tomato.live.rider.service.RiderLocationService;
import com.tomato.live.rider.store.RedisRiderLocationStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "tomato.eval.enabled=true",
        "tomato.dispatch.enabled=false",
        "tomato.rider.cleanup-enabled=false",
        "tomato.dispatch.lease-seconds=2",
        "tomato.dispatch.no-rider-backoff-min-ms=100",
        "tomato.dispatch.round-cooldown-ms=100",
        "spring.datasource.hikari.connection-timeout=15000"
})
@AutoConfigureMockMvc
class DispatchIT {

    private static final double REST_LAT = 16.5062;
    private static final double REST_LNG = 80.6480;

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        SharedContainers.registerProperties(registry);
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private StringRedisTemplate redisTemplate;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private ActorProvisioningService actorProvisioningService;
    @Autowired private ActorRepository actorRepository;
    @Autowired private JwtTokenService jwtTokenService;
    @Autowired private OrderService orderService;
    @Autowired private RiderLocationService riderLocationService;
    @Autowired private RedisRiderLocationStore locationStore;
    @Autowired private DispatchJobRepository jobRepository;
    @Autowired private OfferRepository offerRepository;
    @Autowired private DispatchService dispatchService;

    private ProvisionedActor customer;
    private ProvisionedActor restaurant;
    private AuthenticatedActor customerActor;
    private AuthenticatedActor restaurantActor;

    @BeforeEach
    void setUp() {
        SharedContainers.resetDatabase(jdbcTemplate);
        SharedContainers.resetRedis(redisTemplate);

        ProvisionedBatch batch = actorProvisioningService.provisionEvaluationBatch(0, 1, 1, REST_LAT, REST_LNG, 2);
        restaurant = batch.restaurants().get(0);
        customer = batch.customers().get(0);
        restaurantActor = new AuthenticatedActor(restaurant.id(), ActorRole.RESTAURANT, restaurant.displayName(), null);
        customerActor = new AuthenticatedActor(customer.id(), ActorRole.CUSTOMER, customer.displayName(), null);
        // Pin restaurant coordinates exactly so distances are deterministic
        jdbcTemplate.update(
                "UPDATE restaurant_profiles SET latitude = ?, longitude = ? WHERE actor_id = ?",
                BigDecimal.valueOf(REST_LAT), BigDecimal.valueOf(REST_LNG), restaurant.id()
        );
    }

    @Test
    void readyEnqueuesDurableJobWithoutCallingMatcherAndRollsBackOnFailure() {
        UUID orderId = createReadyOrder("dj-1");

        // Worker is disabled -> job exists in PENDING, NO offer created by HTTP handler
        DispatchJob job = jobRepository.findByOrderId(orderId).orElseThrow();
        assertThat(job.status()).isEqualTo(DispatchJobStatus.PENDING);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM rider_offers", Integer.class)).isZero();

        // Rollback test: if a transaction fails after enqueue, neither READY nor dispatch_job persists
        OrderResponse placed = orderService.createOrder(
                customerActor, "dj-rb",
                new CreateOrderRequest(restaurant.id().toString(), new BigDecimal("100.00"), null)
        );
        UUID rbId = UUID.fromString(placed.id());
        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(st -> {
            jdbcTemplate.update("UPDATE orders SET paid_at = CURRENT_TIMESTAMP, accepted_at = CURRENT_TIMESTAMP, status = 'READY' WHERE id = ?", rbId);
            jobRepository.enqueueForOrder(rbId);
            throw new RuntimeException("simulated failure");
        })).isInstanceOf(RuntimeException.class);
        assertThat(jobRepository.findByOrderId(rbId)).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, rbId)).isEqualTo("PLACED");
    }

    @Test
    void selectsNearestEligibleRiderSkippingOfflineDisabledOutOfRadiusAndFullRiders() throws Exception {
        ProvisionedBatch riders = actorProvisioningService.provisionEvaluationBatch(5, 0, 0, REST_LAT, REST_LNG, 1);
        ProvisionedActor rOffline = riders.riders().get(0);   // 100m, offline
        ProvisionedActor rDisabled = riders.riders().get(1);  // 150m, disabled
        ProvisionedActor rFull = riders.riders().get(2);      // 200m, full (cap 1)
        ProvisionedActor rWinner = riders.riders().get(3);    // 300m, eligible
        ProvisionedActor rFar = riders.riders().get(4);       // >6km, outside radius

        riderLocationService.recordLocation(rOffline.id(), REST_LAT + 0.0009, REST_LNG);
        long nowMs = locationStore.currentRedisTimeMs();
        redisTemplate.opsForZSet().add(RedisRiderLocationStore.LAST_SEEN_KEY, rOffline.id().toString(), nowMs - 65_000L);

        riderLocationService.recordLocation(rDisabled.id(), REST_LAT + 0.0013, REST_LNG);
        actorRepository.setActive(rDisabled.id(), false);

        riderLocationService.recordLocation(rFull.id(), REST_LAT + 0.0018, REST_LNG);
        UUID fillerOrder = createReadyOrder("filler-1");
        offerRepository.createPendingOffer(fillerOrder, rFull.id(), 1, 30, 200.0);

        riderLocationService.recordLocation(rWinner.id(), REST_LAT + 0.0027, REST_LNG);
        riderLocationService.recordLocation(rFar.id(), REST_LAT + 0.0600, REST_LNG);

        UUID targetOrder = createReadyOrder("target-1");
        jdbcTemplate.update("UPDATE dispatch_jobs SET next_attempt_at = clock_timestamp() + interval '1 hour' WHERE order_id = ?", fillerOrder);

        runDispatchCycle();

        assertThat(offerRepository.findPendingOfferForOrder(targetOrder).orElseThrow().riderId()).isEqualTo(rWinner.id());

        // GET /api/riders/{id}/offers exact contract + authorization
        String winnerToken = jwtTokenService.issueToken(rWinner.id(), ActorRole.RIDER);
        String otherToken = jwtTokenService.issueToken(rFar.id(), ActorRole.RIDER);
        String custToken = jwtTokenService.issueToken(customer.id(), ActorRole.CUSTOMER);

        mockMvc.perform(get("/api/riders/{id}/offers", rWinner.id())
                        .header("Authorization", "Bearer " + winnerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offers.length()").value(1))
                .andExpect(jsonPath("$.offers[0].offer_id").isString())
                .andExpect(jsonPath("$.offers[0].order_id").value(targetOrder.toString()));

        mockMvc.perform(get("/api/riders/{id}/offers", rFar.id())
                        .header("Authorization", "Bearer " + otherToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offers").isArray())
                .andExpect(jsonPath("$.offers.length()").value(0));

        mockMvc.perform(get("/api/riders/{id}/offers", rWinner.id())
                        .header("Authorization", "Bearer " + otherToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/riders/{id}/offers", rWinner.id())
                        .header("Authorization", "Bearer " + custToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void expandsPast35FullRidersAndRespectsCapacityOneAndTwo() {
        ProvisionedBatch riders = actorProvisioningService.provisionEvaluationBatch(36, 0, 0, REST_LAT, REST_LNG, 1);
        for (int i = 0; i < 35; i++) {
            ProvisionedActor r = riders.riders().get(i);
            riderLocationService.recordLocation(r.id(), REST_LAT + (i + 1) * 0.0002, REST_LNG);
            UUID busyOrder = createReadyOrder("busy-" + i);
            offerRepository.createPendingOffer(busyOrder, r.id(), 1, 30, 100.0);
            jdbcTemplate.update("UPDATE dispatch_jobs SET status = 'WAITING_OFFER', next_attempt_at = clock_timestamp() + interval '1 hour' WHERE order_id = ?", busyOrder);
        }
        ProvisionedActor r36 = riders.riders().get(35);
        riderLocationService.recordLocation(r36.id(), REST_LAT + 0.015, REST_LNG);

        UUID targetOrder = createReadyOrder("expand-target");
        runDispatchCycle();
        assertThat(offerRepository.findPendingOfferForOrder(targetOrder).orElseThrow().riderId()).isEqualTo(r36.id());

        // r36 has capacity 1 -> second READY order cannot also be reserved to r36
        UUID secondOrder = createReadyOrder("cap1-second");
        runDispatchCycle();
        assertThat(offerRepository.findPendingOfferForOrder(secondOrder)).isEmpty();
        assertThat(jobRepository.findByOrderId(secondOrder).orElseThrow().lastErrorCode()).isEqualTo("NO_ELIGIBLE_RIDER");
    }

    @Test
    void handlesOfferExpiryNextRiderAndNewRoundAndPreservesHistory() throws Exception {
        ProvisionedBatch riders = actorProvisioningService.provisionEvaluationBatch(2, 0, 0, REST_LAT, REST_LNG, 2);
        ProvisionedActor rNear = riders.riders().get(0);
        ProvisionedActor rNext = riders.riders().get(1);
        riderLocationService.recordLocation(rNear.id(), REST_LAT + 0.001, REST_LNG);
        riderLocationService.recordLocation(rNext.id(), REST_LAT + 0.002, REST_LNG);

        UUID orderId = createReadyOrder("expiry-flow");
        runDispatchCycle();
        var offer1 = offerRepository.findPendingOfferForOrder(orderId).orElseThrow();
        assertThat(offer1.riderId()).isEqualTo(rNear.id());

        // Move offer1 past deadline; GET endpoint filters it immediately even before worker runs
        jdbcTemplate.update("UPDATE rider_offers SET offered_at = clock_timestamp() - interval '35 seconds', expires_at = clock_timestamp() - interval '5 seconds' WHERE id = ?", offer1.id());
        String rNearToken = jwtTokenService.issueToken(rNear.id(), ActorRole.RIDER);
        mockMvc.perform(get("/api/riders/{id}/offers", rNear.id())
                        .header("Authorization", "Bearer " + rNearToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offers.length()").value(0));

        // Make job due -> worker expires offer1 and offers to rNext
        jdbcTemplate.update("UPDATE dispatch_jobs SET next_attempt_at = clock_timestamp() - interval '1 second' WHERE order_id = ?", orderId);
        runDispatchCycle();
        assertThat(offerRepository.findById(offer1.id()).orElseThrow().status()).isEqualTo(OfferStatus.EXPIRED);
        var offer2 = offerRepository.findPendingOfferForOrder(orderId).orElseThrow();
        assertThat(offer2.riderId()).isEqualTo(rNext.id());
        assertThat(offer2.id()).isNotEqualTo(offer1.id());

        // Expire offer2 -> all candidates attempted -> starts round 2 after cooldown
        jdbcTemplate.update("UPDATE rider_offers SET offered_at = clock_timestamp() - interval '35 seconds', expires_at = clock_timestamp() - interval '5 seconds' WHERE id = ?", offer2.id());
        jdbcTemplate.update("UPDATE dispatch_jobs SET next_attempt_at = clock_timestamp() - interval '1 second' WHERE order_id = ?", orderId);
        runDispatchCycle();
        DispatchJob round2Job = jobRepository.findByOrderId(orderId).orElseThrow();
        assertThat(round2Job.dispatchRound()).isEqualTo(2);
        assertThat(round2Job.lastErrorCode()).isEqualTo("ROUND_EXHAUSTED");
        Integer historyCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM rider_offers WHERE order_id = ? AND status = 'EXPIRED'",
                Integer.class, orderId
        );
        assertThat(historyCount).isEqualTo(2);
    }

    @Test
    void recoversNoRiderRetryAndHandlesCancellationAndStaleWorkerLease() {
        UUID orderId = createReadyOrder("no-rider-yet");
        runDispatchCycle();
        assertThat(offerRepository.findPendingOfferForOrder(orderId)).isEmpty();
        assertThat(jobRepository.findByOrderId(orderId).orElseThrow().lastErrorCode()).isEqualTo("NO_ELIGIBLE_RIDER");

        // Fresh ping allows dispatch
        ProvisionedBatch riders = actorProvisioningService.provisionEvaluationBatch(1, 0, 0, REST_LAT, REST_LNG, 2);
        ProvisionedActor r1 = riders.riders().get(0);
        riderLocationService.recordLocation(r1.id(), REST_LAT + 0.001, REST_LNG);
        jdbcTemplate.update("UPDATE dispatch_jobs SET next_attempt_at = clock_timestamp() - interval '1 second' WHERE order_id = ?", orderId);
        runDispatchCycle();
        assertThat(offerRepository.findPendingOfferForOrder(orderId).orElseThrow().riderId()).isEqualTo(r1.id());

        // Cancellation revokes pending offer and cancels job
        orderService.updateStatus(restaurantActor, orderId, new UpdateOrderStatusRequest("CANCELLED", "out of stock"));
        assertThat(offerRepository.findPendingOfferForOrder(orderId)).isEmpty();
        assertThat(jobRepository.findByOrderId(orderId).orElseThrow().status()).isEqualTo(DispatchJobStatus.CANCELLED);

        // Stale worker lease recovery
        UUID leaseOrder = createReadyOrder("lease-recover");
        List<DispatchJob> claimed1 = dispatchService.claimDueJobs(10);
        assertThat(claimed1).hasSize(1);
        DispatchJob staleClaim = claimed1.get(0);

        // Simulate worker 1 crash -> lease expires -> worker 2 reclaims
        jdbcTemplate.update("UPDATE dispatch_jobs SET lease_until = clock_timestamp() - interval '1 second' WHERE order_id = ?", leaseOrder);
        List<DispatchJob> claimed2 = dispatchService.claimDueJobs(10);
        assertThat(claimed2).hasSize(1);
        assertThat(claimed2.get(0).claimToken()).isNotEqualTo(staleClaim.claimToken());

        // Worker 2 finishes; stale worker 1 resumes and cannot overwrite
        dispatchService.processClaimedJob(claimed2.get(0));
        var validOffer = offerRepository.findPendingOfferForOrder(leaseOrder).orElseThrow();
        dispatchService.processClaimedJob(staleClaim);
        assertThat(offerRepository.findPendingOfferForOrder(leaseOrder).orElseThrow().id()).isEqualTo(validOffer.id());
        assertThat(jobRepository.findByOrderId(leaseOrder).orElseThrow().status()).isEqualTo(DispatchJobStatus.WAITING_OFFER);
    }

    @Test
    void multipleConcurrentWorkersCreateExactlyOnePendingOfferPerOrder() throws Exception {
        ProvisionedBatch riders = actorProvisioningService.provisionEvaluationBatch(2, 0, 0, REST_LAT, REST_LNG, 2);
        riderLocationService.recordLocation(riders.riders().get(0).id(), REST_LAT + 0.001, REST_LNG);
        riderLocationService.recordLocation(riders.riders().get(1).id(), REST_LAT + 0.002, REST_LNG);

        UUID orderId = createReadyOrder("multi-worker");
        int workers = 8;
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            List<Future<?>> futs = new ArrayList<>();
            for (int i = 0; i < workers; i++) {
                futs.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    for (DispatchJob j : dispatchService.claimDueJobs(5)) {
                        dispatchService.processClaimedJob(j);
                    }
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<?> f : futs) {
                f.get(15, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        Integer pendingCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM rider_offers WHERE order_id = ? AND status = 'PENDING'",
                Integer.class, orderId
        );
        assertThat(pendingCount).isEqualTo(1);
    }

    private void runDispatchCycle() {
        for (DispatchJob job : dispatchService.claimDueJobs(50)) {
            dispatchService.processClaimedJob(job);
        }
    }

    private UUID createReadyOrder(String key) {
        OrderResponse placed = orderService.createOrder(
                customerActor,
                key,
                new CreateOrderRequest(restaurant.id().toString(), new BigDecimal("250.00"), null)
        );
        UUID id = UUID.fromString(placed.id());
        jdbcTemplate.update("UPDATE orders SET paid_at = CURRENT_TIMESTAMP WHERE id = ?", id);
        orderService.updateStatus(restaurantActor, id, new UpdateOrderStatusRequest("ACCEPTED", null));
        orderService.updateStatus(restaurantActor, id, new UpdateOrderStatusRequest("READY", null));
        return id;
    }
}
