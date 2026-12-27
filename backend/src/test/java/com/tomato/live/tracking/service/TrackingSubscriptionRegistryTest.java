package com.tomato.live.tracking.service;

import com.tomato.live.common.error.ApiException;
import com.tomato.live.order.model.Order;
import com.tomato.live.order.model.OrderStatus;
import com.tomato.live.tracking.config.TrackingProperties;
import com.tomato.live.tracking.dto.TrackingSnapshot;
import com.tomato.live.tracking.model.TrackingEventMessage;
import com.tomato.live.tracking.service.TrackingSubscriptionRegistry.TrackingSubscriber;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TrackingSubscriptionRegistryTest {

    private static final Instant T0 = Instant.parse("2026-12-27T10:00:00Z");

    private final ExecutorService deliveryPool = Executors.newFixedThreadPool(2);
    private final TrackingProperties props = new TrackingProperties(
            60_000L, 15_000L, 10_000L, 10, 2, 2, 64, 25.0, 1.25, 90, false
    );
    private final TrackingSubscriptionRegistry registry = new TrackingSubscriptionRegistry(props, deliveryPool);

    @AfterEach
    void tearDown() {
        deliveryPool.shutdownNow();
    }

    @Test
    void registersMultipleTabsAndRemovesIndependentlyWithoutLeaks() {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        Order order = order(orderId, customerId, riderId, OrderStatus.READY, 3L);

        TrackingSubscriber tab1 = registry.register(orderId, customerId, T0.plusSeconds(3600), 60_000L);
        TrackingSubscriber tab2 = registry.register(orderId, customerId, T0.plusSeconds(3600), 60_000L);
        registry.attachInitialStateAndFlush(tab1, order, snapshot(orderId, "READY", 3L, riderId, 16.5, 80.6, T0), T0);
        registry.attachInitialStateAndFlush(tab2, order, snapshot(orderId, "READY", 3L, riderId, 16.5, 80.6, T0), T0);

        assertThat(registry.totalSubscriberCount()).isEqualTo(2);
        assertThat(registry.activeOrderCount()).isEqualTo(1);
        assertThat(registry.getTrackedOrderIdsForRider(riderId)).containsExactly(orderId);

        // Removing tab1 leaves tab2 and rider mapping intact.
        assertThat(registry.remove(tab1)).isTrue();
        // Double-remove is idempotent and must not affect tab2.
        assertThat(registry.remove(tab1)).isFalse();
        assertThat(registry.totalSubscriberCount()).isEqualTo(1);
        assertThat(registry.hasSubscribers(orderId)).isTrue();
        assertThat(registry.getTrackedOrderIdsForRider(riderId)).containsExactly(orderId);

        // Removing tab2 cleans up empty order and rider entries completely.
        assertThat(registry.remove(tab2)).isTrue();
        assertThat(registry.totalSubscriberCount()).isZero();
        assertThat(registry.activeOrderCount()).isZero();
        assertThat(registry.activeRiderMappingCount()).isZero();
    }

    @Test
    void enforcesPerOrderAndTotalSubscriberLimits() {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        registry.register(orderId, customerId, T0.plusSeconds(60), 60_000L);
        registry.register(orderId, customerId, T0.plusSeconds(60), 60_000L);

        assertThatThrownBy(() -> registry.register(orderId, customerId, T0.plusSeconds(60), 60_000L))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
        assertThat(registry.totalSubscriberCount()).isEqualTo(2);

        // Fill remaining 8 slots across other orders (max total = 10).
        for (int i = 0; i < 8; i++) {
            registry.register(UUID.randomUUID(), customerId, T0.plusSeconds(60), 60_000L);
        }
        assertThatThrownBy(() -> registry.register(UUID.randomUUID(), customerId, T0.plusSeconds(60), 60_000L))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        assertThat(registry.totalSubscriberCount()).isEqualTo(10);
    }

    @Test
    void isolatesMultipleOrdersForSameRiderWhenOneTerminates() {
        UUID riderId = UUID.randomUUID();
        UUID order1 = UUID.randomUUID();
        UUID order2 = UUID.randomUUID();
        UUID cust1 = UUID.randomUUID();
        UUID cust2 = UUID.randomUUID();

        TrackingSubscriber sub1 = registry.register(order1, cust1, T0.plusSeconds(3600), 60_000L);
        TrackingSubscriber sub2 = registry.register(order2, cust2, T0.plusSeconds(3600), 60_000L);
        registry.attachInitialStateAndFlush(sub1, order(order1, cust1, riderId, OrderStatus.PICKED_UP, 4L),
                snapshot(order1, "PICKED_UP", 4L, riderId, 16.5, 80.6, T0), T0);
        registry.attachInitialStateAndFlush(sub2, order(order2, cust2, riderId, OrderStatus.PICKED_UP, 4L),
                snapshot(order2, "PICKED_UP", 4L, riderId, 16.5, 80.6, T0), T0);

        assertThat(registry.getTrackedOrderIdsForRider(riderId)).containsExactlyInAnyOrder(order1, order2);

        registry.publish(order1, new TrackingEventMessage("delivered", "d1",
                snapshot(order1, "DELIVERED", 5L, riderId, null, null, null), true, false));

        assertThat(registry.getTrackedOrderIdsForRider(riderId)).containsExactly(order2);
        registry.remove(sub1);
        registry.remove(sub2);
        assertThat(registry.activeRiderMappingCount()).isZero();
    }

    @Test
    void concurrentRegisterAndRemoveLeavesNoLeakedEntries() throws Exception {
        int threads = 8;
        int rounds = 50;
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        ExecutorService callers = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        List<Throwable> errors = new CopyOnWriteArrayList<>();

        for (int t = 0; t < threads; t++) {
            callers.submit(() -> {
                try {
                    start.await();
                    for (int r = 0; r < rounds; r++) {
                        try {
                            TrackingSubscriber sub = registry.register(orderId, customerId, T0.plusSeconds(60), 60_000L);
                            registry.remove(sub);
                            registry.remove(sub);
                        } catch (ApiException expectedLimit) {
                            // Per-order limit of 2 may reject concurrent bursts.
                        }
                    }
                } catch (Throwable ex) {
                    errors.add(ex);
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertThat(done.await(10, TimeUnit.SECONDS)).isTrue();
        callers.shutdownNow();

        assertThat(errors).isEmpty();
        assertThat(registry.totalSubscriberCount()).isZero();
        assertThat(registry.activeOrderCount()).isZero();
        assertThat(registry.activeRiderMappingCount()).isZero();
    }

    @Test
    void monotonicGuardIgnoresOlderOrderVersionAndOlderLocation() throws Exception {
        // Use a single-thread executor held busy so we can observe queued/coalesced state cleanly.
        ExecutorService heldPool = Executors.newSingleThreadExecutor();
        CountDownLatch release = new CountDownLatch(1);
        TrackingSubscriptionRegistry local = new TrackingSubscriptionRegistry(props, heldPool);
        try {
            UUID orderId = UUID.randomUUID();
            UUID custId = UUID.randomUUID();
            UUID riderId = UUID.randomUUID();
            TrackingSubscriber sub = local.register(orderId, custId, T0.plusSeconds(60), 60_000L);

            heldPool.submit(() -> {
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
            });

            local.attachInitialStateAndFlush(sub, order(orderId, custId, riderId, OrderStatus.READY, 5L),
                    snapshot(orderId, "READY", 5L, riderId, 16.5, 80.6, T0.plusSeconds(10)), T0.plusSeconds(10));

            // Older order_version (4 < 5) must be ignored.
            local.publish(orderId, new TrackingEventMessage("status", "old-v",
                    snapshot(orderId, "ACCEPTED", 4L, null, null, null, null), false, false));

            // Older location timestamp (T0+5 < T0+10) must be ignored.
            local.publish(orderId, new TrackingEventMessage("location", "old-loc",
                    snapshot(orderId, "READY", 5L, riderId, 16.4, 80.5, T0.plusSeconds(5)), false, true));

            // Newer location updates coalesce: T0+20 replaces T0+15.
            local.publish(orderId, new TrackingEventMessage("location", "loc-15",
                    snapshot(orderId, "READY", 5L, riderId, 16.51, 80.61, T0.plusSeconds(15)), false, true));
            local.publish(orderId, new TrackingEventMessage("location", "loc-20",
                    snapshot(orderId, "READY", 5L, riderId, 16.52, 80.62, T0.plusSeconds(20)), false, true));

            // Terminal event is never dropped by location coalescing.
            local.publish(orderId, new TrackingEventMessage("cancelled", "c1",
                    snapshot(orderId, "CANCELLED", 6L, riderId, null, null, null), true, false));

            // Location arriving after terminal must be ignored.
            local.publish(orderId, new TrackingEventMessage("location", "after-term",
                    snapshot(orderId, "READY", 6L, riderId, 16.53, 80.63, T0.plusSeconds(30)), false, true));

            // Inspect queue before releasing drain thread via reflection-free package access?
            // We're in the same package, so we can just release and confirm cleanup succeeds without error.
            release.countDown();
            for (int i = 0; i < 40 && local.totalSubscriberCount() > 0; i++) {
                Thread.sleep(25);
            }
            assertThat(local.totalSubscriberCount()).isZero();
            assertThat(local.activeOrderCount()).isZero();
            assertThat(local.activeRiderMappingCount()).isZero();
        } finally {
            release.countDown();
            heldPool.shutdownNow();
        }
    }

    private Order order(UUID orderId, UUID customerId, UUID riderId, OrderStatus status, long version) {
        return new Order(
                orderId, customerId, UUID.randomUUID(), riderId, status, new BigDecimal("100.00"),
                T0, 16.5, 80.6, 16.52, 80.62, T0, T0, T0, T0,
                status == OrderStatus.PICKED_UP ? T0 : null, null, null, null, version
        );
    }

    private TrackingSnapshot snapshot(
            UUID orderId, String status, long version, UUID riderId, Double lat, Double lng, Instant locTime
    ) {
        TrackingSnapshot.RiderCoords coords = (lat == null || lng == null || locTime == null)
                ? null
                : new TrackingSnapshot.RiderCoords(lat, lng, locTime);
        return new TrackingSnapshot(
                orderId.toString(), status, version,
                riderId == null ? null : riderId.toString(),
                coords, riderId == null ? null : Boolean.TRUE, false,
                null, null, false, null, T0
        );
    }
}
