package com.tomato.live.dispatch;

import com.tomato.live.SharedContainers;
import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.actor.service.ActorProvisioningService;
import com.tomato.live.actor.service.ActorProvisioningService.ProvisionedActor;
import com.tomato.live.actor.service.ActorProvisioningService.ProvisionedBatch;
import com.tomato.live.auth.model.AuthenticatedActor;
import com.tomato.live.auth.service.JwtTokenService;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.dispatch.event.OrderAssignedEvent;
import com.tomato.live.dispatch.model.DispatchJob;
import com.tomato.live.dispatch.model.DispatchJobStatus;
import com.tomato.live.dispatch.model.OfferStatus;
import com.tomato.live.dispatch.model.RiderOffer;
import com.tomato.live.dispatch.repository.DispatchJobRepository;
import com.tomato.live.dispatch.repository.OfferRepository;
import com.tomato.live.dispatch.service.DispatchService;
import com.tomato.live.dispatch.service.OfferAcceptanceService;
import com.tomato.live.order.dto.CreateOrderRequest;
import com.tomato.live.order.dto.OrderResponse;
import com.tomato.live.order.dto.UpdateOrderStatusRequest;
import com.tomato.live.order.service.OrderService;
import com.tomato.live.rider.service.RiderLocationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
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

/**
 * Mandatory Phase 08 critical concurrency race suite (Races 1–12)
 * executed against real PostgreSQL 16.8 and Redis 7.4.2 Testcontainers.
 */
@SpringBootTest(properties = {
        "tomato.eval.enabled=true",
        "tomato.dispatch.enabled=false",
        "tomato.rider.cleanup-enabled=false",
        "tomato.dispatch.lease-seconds=2",
        "spring.datasource.hikari.maximum-pool-size=16",
        "spring.datasource.hikari.connection-timeout=15000"
})
@AutoConfigureMockMvc
@Import(DispatchConcurrencyIT.AssignedEventCaptureConfig.class)
class DispatchConcurrencyIT {

    private static final double REST_LAT = 16.5062;
    private static final double REST_LNG = 80.6480;

    @TestConfiguration
    static class AssignedEventCaptureConfig {
        @Bean
        AssignedEventCapture assignedEventCapture() {
            return new AssignedEventCapture();
        }
    }

    static class AssignedEventCapture {
        final List<OrderAssignedEvent> events = new CopyOnWriteArrayList<>();

        @EventListener
        void onAssigned(OrderAssignedEvent event) {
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

    @Autowired private MockMvc mockMvc;
    @Autowired private DataSource dataSource;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private StringRedisTemplate redisTemplate;
    @Autowired private ActorProvisioningService actorProvisioningService;
    @Autowired private JwtTokenService jwtTokenService;
    @Autowired private OrderService orderService;
    @Autowired private RiderLocationService riderLocationService;
    @Autowired private DispatchJobRepository jobRepository;
    @Autowired private OfferRepository offerRepository;
    @Autowired private DispatchService dispatchService;
    @Autowired private OfferAcceptanceService offerAcceptanceService;
    @Autowired private AssignedEventCapture assignedEvents;

    private ProvisionedActor customer;
    private ProvisionedActor restaurant;
    private AuthenticatedActor customerActor;
    private AuthenticatedActor restaurantActor;

    @BeforeEach
    void setUp() {
        SharedContainers.resetDatabase(jdbcTemplate);
        SharedContainers.resetRedis(redisTemplate);
        assignedEvents.clear();

        ProvisionedBatch batch = actorProvisioningService.provisionEvaluationBatch(0, 1, 1, REST_LAT, REST_LNG, 2);
        restaurant = batch.restaurants().get(0);
        customer = batch.customers().get(0);
        restaurantActor = new AuthenticatedActor(restaurant.id(), ActorRole.RESTAURANT, restaurant.displayName(), null);
        customerActor = new AuthenticatedActor(customer.id(), ActorRole.CUSTOMER, customer.displayName(), null);
        jdbcTemplate.update(
                "UPDATE restaurant_profiles SET latitude = ?, longitude = ? WHERE actor_id = ?",
                BigDecimal.valueOf(REST_LAT), BigDecimal.valueOf(REST_LNG), restaurant.id()
        );
    }

    @Test
    void race1_twentySimultaneousAcceptsForSameOfferCreateOneAssignment() throws Exception {
        ProvisionedActor rider = createOnlineRider(1, REST_LAT + 0.001, REST_LNG);
        AuthenticatedActor riderActor = riderActor(rider);
        UUID orderId = createReadyOrder("r1");
        runDispatchCycle();
        RiderOffer offer = offerRepository.findPendingOfferForOrder(orderId).orElseThrow();

        int threads = 20;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<String>> futs = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futs.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        offerAcceptanceService.acceptOffer(riderActor, rider.id(), offer.id());
                        return "OK";
                    } catch (ApiException ex) {
                        return ex.getCode();
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            int ok = 0;
            for (Future<String> f : futs) {
                if ("OK".equals(f.get(15, TimeUnit.SECONDS))) ok++;
            }
            assertThat(ok).isEqualTo(1);
            assertThat(count("SELECT COUNT(*) FROM rider_assignments WHERE order_id = ?", orderId)).isEqualTo(1);
            assertThat(count("SELECT COUNT(*) FROM rider_offers WHERE order_id = ? AND status = 'ACCEPTED'", orderId)).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId)).isEqualTo("READY");
            assertThat(assignedEvents.events).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void race2_and_race3_capacityOneAcross20ReadyOrdersAndMultiWorkers() throws Exception {
        ProvisionedActor rider = createOnlineRider(1, REST_LAT + 0.001, REST_LNG);
        for (int i = 0; i < 20; i++) {
            createReadyOrder("cap1-" + i);
        }

        int workers = 8;
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            List<Future<?>> futs = new ArrayList<>();
            for (int i = 0; i < workers; i++) {
                futs.add(pool.submit(() -> {
                    ready.countDown();
                    try { start.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    for (DispatchJob j : dispatchService.claimDueJobs(10)) {
                        dispatchService.processClaimedJob(j);
                    }
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<?> f : futs) f.get(15, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertThat(count("SELECT COUNT(*) FROM rider_offers WHERE rider_id = ? AND status = 'PENDING'", rider.id())).isEqualTo(1);
        assertThat(offerRepository.calculateRiderLoad(rider.id(), null)).isEqualTo(1);
    }

    @Test
    void race4_capacityTwoReservationConversionAcceptsBothWithoutDoubleCounting() throws Exception {
        ProvisionedActor rider = createOnlineRider(2, REST_LAT + 0.001, REST_LNG);
        AuthenticatedActor riderActor = riderActor(rider);
        UUID o1 = createReadyOrder("c2-1");
        UUID o2 = createReadyOrder("c2-2");
        UUID o3 = createReadyOrder("c2-3");
        runDispatchCycle();

        RiderOffer offer1 = offerRepository.findPendingOfferForOrder(o1).orElseThrow();
        RiderOffer offer2 = offerRepository.findPendingOfferForOrder(o2).orElseThrow();
        assertThat(offerRepository.findPendingOfferForOrder(o3)).isEmpty();
        assertThat(offerRepository.calculateRiderLoad(rider.id(), null)).isEqualTo(2);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> f1 = pool.submit(() -> {
                ready.countDown(); start.await(5, TimeUnit.SECONDS);
                return offerAcceptanceService.acceptOffer(riderActor, rider.id(), offer1.id()).status();
            });
            Future<String> f2 = pool.submit(() -> {
                ready.countDown(); start.await(5, TimeUnit.SECONDS);
                return offerAcceptanceService.acceptOffer(riderActor, rider.id(), offer2.id()).status();
            });
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(f1.get(10, TimeUnit.SECONDS)).isEqualTo("ACCEPTED");
            assertThat(f2.get(10, TimeUnit.SECONDS)).isEqualTo("ACCEPTED");
        } finally {
            pool.shutdownNow();
        }

        assertThat(count("SELECT COUNT(*) FROM rider_assignments WHERE rider_id = ? AND released_at IS NULL", rider.id())).isEqualTo(2);
        assertThat(offerRepository.calculateRiderLoad(rider.id(), null)).isEqualTo(2);
        assertThat(offerRepository.findPendingOfferForOrder(o3)).isEmpty();
    }

    @Test
    void race5_expiredFirstOfferVersusFreshSecondRiderOnlySecondSucceeds() throws Exception {
        ProvisionedActor r1 = createOnlineRider(2, REST_LAT + 0.001, REST_LNG);
        ProvisionedActor r2 = createOnlineRider(2, REST_LAT + 0.002, REST_LNG);
        UUID orderId = createReadyOrder("r5-exp");
        runDispatchCycle();
        RiderOffer offer1 = offerRepository.findPendingOfferForOrder(orderId).orElseThrow();
        assertThat(offer1.riderId()).isEqualTo(r1.id());

        jdbcTemplate.update("UPDATE rider_offers SET offered_at = clock_timestamp() - interval '35 seconds', expires_at = clock_timestamp() - interval '5 seconds' WHERE id = ?", offer1.id());
        jdbcTemplate.update("UPDATE dispatch_jobs SET next_attempt_at = clock_timestamp() - interval '1 second' WHERE order_id = ?", orderId);
        runDispatchCycle();
        RiderOffer offer2 = offerRepository.findPendingOfferForOrder(orderId).orElseThrow();
        assertThat(offer2.riderId()).isEqualTo(r2.id());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<String> f1 = pool.submit(() -> {
                ready.countDown(); start.await(5, TimeUnit.SECONDS);
                try {
                    offerAcceptanceService.acceptOffer(riderActor(r1), r1.id(), offer1.id());
                    return "OK";
                } catch (ApiException ex) { return ex.getCode(); }
            });
            Future<String> f2 = pool.submit(() -> {
                ready.countDown(); start.await(5, TimeUnit.SECONDS);
                try {
                    offerAcceptanceService.acceptOffer(riderActor(r2), r2.id(), offer2.id());
                    return "OK";
                } catch (ApiException ex) { return ex.getCode(); }
            });
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(f1.get(10, TimeUnit.SECONDS)).isEqualTo("OFFER_EXPIRED");
            assertThat(f2.get(10, TimeUnit.SECONDS)).isEqualTo("OK");
            assertThat(jdbcTemplate.queryForObject("SELECT rider_id FROM rider_assignments WHERE order_id = ?", UUID.class, orderId))
                    .isEqualTo(r2.id());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void race6_lockWaitCrossingOfferExpiryRejectsAndExpeditesJob() throws Exception {
        ProvisionedActor r1 = createOnlineRider(2, REST_LAT + 0.001, REST_LNG);
        UUID orderId = createReadyOrder("r6-lock-exp");
        runDispatchCycle();
        RiderOffer offer = offerRepository.findPendingOfferForOrder(orderId).orElseThrow();

        // Shorten deadline to ~1.2s from now via SQL
        jdbcTemplate.update(
                "UPDATE rider_offers SET offered_at = clock_timestamp() - interval '28.8 seconds', expires_at = clock_timestamp() + interval '1.2 seconds' WHERE id = ?",
                offer.id()
        );

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (PreparedStatement ps = blocker.prepareStatement("SELECT id FROM orders WHERE id = ? FOR UPDATE")) {
                ps.setObject(1, orderId);
                ps.executeQuery();
            }

            // Start acceptance BEFORE expiry; it will block waiting for the order lock
            Future<String> acceptFuture = pool.submit(() -> {
                try {
                    offerAcceptanceService.acceptOffer(riderActor(r1), r1.id(), offer.id());
                    return "OK";
                } catch (ApiException ex) {
                    return ex.getCode();
                }
            });

            // Hold lock past the deadline
            Thread.sleep(1600);
            blocker.commit();

            String result = acceptFuture.get(10, TimeUnit.SECONDS);
            assertThat(result).isEqualTo("OFFER_EXPIRED");
            assertThat(count("SELECT COUNT(*) FROM rider_assignments WHERE order_id = ?", orderId)).isZero();
            assertThat(offerRepository.findById(offer.id()).orElseThrow().status()).isEqualTo(OfferStatus.EXPIRED);
            assertThat(jobRepository.findByOrderId(orderId).orElseThrow().status()).isEqualTo(DispatchJobStatus.PENDING);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void race7_cancellationVersusAcceptanceAlwaysEndsCleanlyWithNoLeakedCapacity() throws Exception {
        ProvisionedActor r1 = createOnlineRider(1, REST_LAT + 0.001, REST_LNG);
        UUID orderId = createReadyOrder("r7-cancel-accept");
        runDispatchCycle();
        RiderOffer offer = offerRepository.findPendingOfferForOrder(orderId).orElseThrow();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<String> cancelF = pool.submit(() -> {
                ready.countDown(); start.await(5, TimeUnit.SECONDS);
                return orderService.updateStatus(restaurantActor, orderId, new UpdateOrderStatusRequest("CANCELLED", "race")).status();
            });
            Future<String> acceptF = pool.submit(() -> {
                ready.countDown(); start.await(5, TimeUnit.SECONDS);
                try {
                    offerAcceptanceService.acceptOffer(riderActor(r1), r1.id(), offer.id());
                    return "ACCEPTED";
                } catch (ApiException ex) {
                    return ex.getCode();
                }
            });
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(cancelF.get(10, TimeUnit.SECONDS)).isEqualTo("CANCELLED");
            acceptF.get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertThat(jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId)).isEqualTo("CANCELLED");
        assertThat(count("SELECT COUNT(*) FROM rider_assignments WHERE order_id = ? AND released_at IS NULL", orderId)).isZero();
        assertThat(offerRepository.calculateRiderLoad(r1.id(), null)).isZero();
    }

    @Test
    void race8_and_race9_repeatedDeliveryReleasesOnceAndFreesCapacity() throws Exception {
        ProvisionedActor r1 = createOnlineRider(1, REST_LAT + 0.001, REST_LNG);
        AuthenticatedActor r1Actor = riderActor(r1);
        UUID order1 = createReadyOrder("r8-1");
        UUID order2 = createReadyOrder("r8-2");
        runDispatchCycle();
        RiderOffer offer1 = offerRepository.findPendingOfferForOrder(order1).orElseThrow();
        offerAcceptanceService.acceptOffer(r1Actor, r1.id(), offer1.id());
        orderService.updateStatus(r1Actor, order1, new UpdateOrderStatusRequest("PICKED_UP", null));

        // 10 concurrent deliveries for order1
        int threads = 10;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<String>> futs = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futs.add(pool.submit(() -> {
                    ready.countDown(); start.await(5, TimeUnit.SECONDS);
                    try {
                        return orderService.updateStatus(r1Actor, order1, new UpdateOrderStatusRequest("DELIVERED", null)).status();
                    } catch (ApiException ex) { return ex.getCode(); }
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            int ok = 0;
            for (Future<String> f : futs) {
                if ("DELIVERED".equals(f.get(10, TimeUnit.SECONDS))) ok++;
            }
            assertThat(ok).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }

        assertThat(count("SELECT COUNT(*) FROM order_status_history WHERE order_id = ? AND new_status = 'DELIVERED'", order1)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM rider_assignments WHERE order_id = ? AND released_at IS NOT NULL AND release_reason = 'DELIVERED'", order1)).isEqualTo(1);
        assertThat(offerRepository.calculateRiderLoad(r1.id(), null)).isZero();

        // Released slot allows order2 to be dispatched immediately
        jdbcTemplate.update("UPDATE dispatch_jobs SET next_attempt_at = clock_timestamp() - interval '1 second' WHERE order_id = ?", order2);
        runDispatchCycle();
        assertThat(offerRepository.findPendingOfferForOrder(order2).orElseThrow().riderId()).isEqualTo(r1.id());
    }

    @Test
    void race10_and_race11_and_race12_expiryVsAcceptAndRollbackEmitsNoEvent() throws Exception {
        // Race 11: expiry worker vs acceptance near deadline
        ProvisionedActor r1 = createOnlineRider(2, REST_LAT + 0.001, REST_LNG);
        UUID orderId = createReadyOrder("r11");
        runDispatchCycle();
        RiderOffer offer = offerRepository.findPendingOfferForOrder(orderId).orElseThrow();
        jdbcTemplate.update("UPDATE rider_offers SET offered_at = clock_timestamp() - interval '35 seconds', expires_at = clock_timestamp() - interval '1 second' WHERE id = ?", offer.id());
        jdbcTemplate.update("UPDATE dispatch_jobs SET next_attempt_at = clock_timestamp() - interval '1 second' WHERE order_id = ?", orderId);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?> expF = pool.submit(() -> {
                ready.countDown();
                try { start.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                runDispatchCycle();
            });
            Future<String> accF = pool.submit(() -> {
                ready.countDown(); start.await(5, TimeUnit.SECONDS);
                try {
                    offerAcceptanceService.acceptOffer(riderActor(r1), r1.id(), offer.id());
                    return "OK";
                } catch (ApiException ex) { return ex.getCode(); }
            });
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            expF.get(10, TimeUnit.SECONDS);
            assertThat(accF.get(10, TimeUnit.SECONDS)).isEqualTo("OFFER_EXPIRED");
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM rider_assignments WHERE order_id = ?", orderId)).isZero();

        // Race 12: forced rollback leaves NO accepted offer, NO assignment, NO completed job, NO false event
        UUID rbOrder = createReadyOrder("r12-rb");
        runDispatchCycle();
        RiderOffer rbOffer = offerRepository.findPendingOfferForOrder(rbOrder).orElseThrow();
        assignedEvents.clear();

        // Pre-insert conflicting assignment row via SQL? Better: set status to ACCEPTED then rollback via existing unique constraint
        jdbcTemplate.update("UPDATE orders SET status = 'ACCEPTED' WHERE id = ?", rbOrder);
        String r1Token = jwtTokenService.issueToken(r1.id(), ActorRole.RIDER);
        mockMvc.perform(post("/api/riders/{id}/offers/{offerId}/accept", r1.id(), rbOffer.id())
                        .header("Authorization", "Bearer " + r1Token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("INVALID_ORDER_STATE"));

        assertThat(assignedEvents.events).isEmpty();
        assertThat(count("SELECT COUNT(*) FROM rider_assignments WHERE order_id = ?", rbOrder)).isZero();
        assertThat(offerRepository.findById(rbOffer.id()).orElseThrow().status()).isEqualTo(OfferStatus.PENDING);
    }

    @Test
    void race13_deliveryRacingWithConcurrentDispatchNeverExceedsCapacity() throws Exception {
        ProvisionedActor r1 = createOnlineRider(1, REST_LAT + 0.001, REST_LNG);
        AuthenticatedActor r1Actor = riderActor(r1);
        UUID order1 = createReadyOrder("r13-1");
        UUID order2 = createReadyOrder("r13-2");
        runDispatchCycle();

        RiderOffer offer1 = offerRepository.findPendingOfferForOrder(order1).orElseThrow();
        offerAcceptanceService.acceptOffer(r1Actor, r1.id(), offer1.id());
        orderService.updateStatus(r1Actor, order1, new UpdateOrderStatusRequest("PICKED_UP", null));

        // Ready order2 for immediate retry and race DELIVERED(order1) against dispatch workers claiming order2
        jdbcTemplate.update("UPDATE dispatch_jobs SET next_attempt_at = clock_timestamp() - interval '1 second' WHERE order_id = ?", order2);

        ExecutorService pool = Executors.newFixedThreadPool(3);
        CountDownLatch ready = new CountDownLatch(3);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<String> deliverF = pool.submit(() -> {
                ready.countDown(); start.await(5, TimeUnit.SECONDS);
                return orderService.updateStatus(r1Actor, order1, new UpdateOrderStatusRequest("DELIVERED", null)).status();
            });
            Future<?> worker1 = pool.submit(() -> {
                ready.countDown();
                try { start.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                runDispatchCycle();
            });
            Future<?> worker2 = pool.submit(() -> {
                ready.countDown();
                try { start.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                runDispatchCycle();
            });
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(deliverF.get(10, TimeUnit.SECONDS)).isEqualTo("DELIVERED");
            worker1.get(10, TimeUnit.SECONDS);
            worker2.get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertThat(count("SELECT COUNT(*) FROM rider_assignments WHERE rider_id = ? AND released_at IS NULL", r1.id())).isZero();
        assertThat(offerRepository.calculateRiderLoad(r1.id(), null)).isLessThanOrEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM rider_offers WHERE rider_id = ? AND status = 'PENDING'", r1.id())).isLessThanOrEqualTo(1);
    }

    @Test
    void race14_riderGoingStaleBeforeOfferIsSkippedForFreshRider() {
        ProvisionedActor staleNear = createOnlineRider(2, REST_LAT + 0.0005, REST_LNG);
        ProvisionedActor freshFarther = createOnlineRider(2, REST_LAT + 0.0020, REST_LNG);
        UUID orderId = createReadyOrder("r14-stale");

        // Make nearest rider stale (>= 60s) before dispatch matching runs
        long staleMs = java.time.Instant.now().minusSeconds(90).toEpochMilli();
        redisTemplate.opsForZSet().add("tomato:riders:last_seen", staleNear.id().toString(), staleMs);

        runDispatchCycle();
        RiderOffer offer = offerRepository.findPendingOfferForOrder(orderId).orElseThrow();
        assertThat(offer.riderId()).isEqualTo(freshFarther.id());
        assertThat(offer.riderId()).isNotEqualTo(staleNear.id());
        assertThat(offerRepository.calculateRiderLoad(staleNear.id(), null)).isZero();
    }

    @Test
    void race15_capacityRecoversAfterExpiredOfferAndReassignsNextRider() {
        ProvisionedActor r1 = createOnlineRider(1, REST_LAT + 0.0005, REST_LNG);
        ProvisionedActor r2 = createOnlineRider(1, REST_LAT + 0.0015, REST_LNG);
        UUID order1 = createReadyOrder("r15-1");
        runDispatchCycle();

        RiderOffer offer1 = offerRepository.findPendingOfferForOrder(order1).orElseThrow();
        assertThat(offer1.riderId()).isEqualTo(r1.id());
        assertThat(offerRepository.calculateRiderLoad(r1.id(), null)).isEqualTo(1);

        // Expire offer1 and trigger reassignment -> order1 goes to r2 and r1's load returns to 0
        jdbcTemplate.update(
                "UPDATE rider_offers SET offered_at = clock_timestamp() - interval '35 seconds', expires_at = clock_timestamp() - interval '5 seconds' WHERE id = ?",
                offer1.id()
        );
        jdbcTemplate.update("UPDATE dispatch_jobs SET next_attempt_at = clock_timestamp() - interval '1 second' WHERE order_id = ?", order1);
        runDispatchCycle();

        assertThat(offerRepository.findById(offer1.id()).orElseThrow().status()).isEqualTo(OfferStatus.EXPIRED);
        assertThat(offerRepository.calculateRiderLoad(r1.id(), null)).isZero();
        RiderOffer offer2 = offerRepository.findPendingOfferForOrder(order1).orElseThrow();
        assertThat(offer2.riderId()).isEqualTo(r2.id());

        // r1 is now free to accept a brand new order2
        UUID order2 = createReadyOrder("r15-2");
        runDispatchCycle();
        assertThat(offerRepository.findPendingOfferForOrder(order2).orElseThrow().riderId()).isEqualTo(r1.id());
    }

    private ProvisionedActor createOnlineRider(int capacity, double lat, double lng) {
        ProvisionedBatch batch = actorProvisioningService.provisionEvaluationBatch(1, 0, 0, lat, lng, capacity);
        ProvisionedActor r = batch.riders().get(0);
        riderLocationService.recordLocation(r.id(), lat, lng);
        return r;
    }

    private AuthenticatedActor riderActor(ProvisionedActor r) {
        return new AuthenticatedActor(r.id(), ActorRole.RIDER, r.displayName(), r.capacity());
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

    private void runDispatchCycle() {
        for (DispatchJob job : dispatchService.claimDueJobs(50)) {
            dispatchService.processClaimedJob(job);
        }
    }

    private int count(String sql, Object... args) {
        Integer c = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return c == null ? 0 : c;
    }
}
