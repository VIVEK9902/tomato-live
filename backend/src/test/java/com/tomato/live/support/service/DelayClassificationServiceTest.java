package com.tomato.live.support.service;

import com.tomato.live.order.model.Order;
import com.tomato.live.order.model.OrderStatus;
import com.tomato.live.rider.model.RiderLocationSnapshot;
import com.tomato.live.support.config.DelaySlaProperties;
import com.tomato.live.support.model.DelayAssessment;
import com.tomato.live.support.model.DelayReason;
import com.tomato.live.support.model.OrderDelayEvidence;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DelayClassificationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-27T12:00:00Z");

    private final DelaySlaProperties sla = new DelaySlaProperties(
            300, 180, 1200, 120, 600, 1800, 500
    );
    private final DelayClassificationService service = new DelayClassificationService(sla);

    @Test
    void classifiesPaymentPendingAndRestaurantAcceptanceBoundaries() {
        // Unpaid PLACED: before (299), exact (300), after (301)
        assertDelay(service.classify(order(OrderStatus.PLACED, null, NOW.minusSeconds(299), null, null, null, null),
                OrderDelayEvidence.empty(), null, false, NOW), DelayReason.PAYMENT_PENDING, false);
        assertDelay(service.classify(order(OrderStatus.PLACED, null, NOW.minusSeconds(300), null, null, null, null),
                OrderDelayEvidence.empty(), null, false, NOW), DelayReason.PAYMENT_PENDING, false);
        assertDelay(service.classify(order(OrderStatus.PLACED, null, NOW.minusSeconds(301), null, null, null, null),
                OrderDelayEvidence.empty(), null, false, NOW), DelayReason.PAYMENT_PENDING, true);

        // Paid PLACED: acceptance threshold = 180s
        assertDelay(service.classify(order(OrderStatus.PLACED, null, NOW.minusSeconds(500), NOW.minusSeconds(180), null, null, null),
                OrderDelayEvidence.empty(), null, false, NOW), DelayReason.ON_TIME, false);
        assertDelay(service.classify(order(OrderStatus.PLACED, null, NOW.minusSeconds(500), NOW.minusSeconds(181), null, null, null),
                OrderDelayEvidence.empty(), null, false, NOW), DelayReason.RESTAURANT_ACCEPTANCE_DELAY, true);
    }

    @Test
    void classifiesPreparationDelayBoundaries() {
        assertDelay(service.classify(order(OrderStatus.ACCEPTED, null, NOW.minusSeconds(1500), NOW.minusSeconds(1400), NOW.minusSeconds(1200), null, null),
                OrderDelayEvidence.empty(), null, false, NOW), DelayReason.ON_TIME, false);
        assertDelay(service.classify(order(OrderStatus.ACCEPTED, null, NOW.minusSeconds(1500), NOW.minusSeconds(1400), NOW.minusSeconds(1201), null, null),
                OrderDelayEvidence.empty(), null, false, NOW), DelayReason.RESTAURANT_PREPARATION_DELAY, true);
    }

    @Test
    void distinguishesOfferTimeoutNoRiderAndMissingEvidence() {
        Order freshReady = order(OrderStatus.READY, null, NOW.minusSeconds(200), NOW.minusSeconds(190), NOW.minusSeconds(180), NOW.minusSeconds(10), null);
        Order lateReady = order(OrderStatus.READY, null, NOW.minusSeconds(400), NOW.minusSeconds(390), NOW.minusSeconds(380), NOW.minusSeconds(121), null);
        Order exactReady = order(OrderStatus.READY, null, NOW.minusSeconds(400), NOW.minusSeconds(390), NOW.minusSeconds(380), NOW.minusSeconds(120), null);

        // Fresh READY with no error -> ON_TIME
        assertDelay(service.classify(freshReady, OrderDelayEvidence.empty(), null, false, NOW), DelayReason.ON_TIME, false);

        // Expired offer with no live pending offer -> OFFER_TIMEOUT
        OrderDelayEvidence expiredEv = new OrderDelayEvidence("PENDING", "OFFER_EXPIRED", 2, 1, null, null, 1, false);
        assertDelay(service.classify(freshReady, expiredEv, null, false, NOW), DelayReason.OFFER_TIMEOUT, true);

        // Dispatch recorded NO_ELIGIBLE_RIDER -> NO_AVAILABLE_RIDER (not delayed at exact threshold, delayed after)
        OrderDelayEvidence noRiderEv = new OrderDelayEvidence("PENDING", "NO_ELIGIBLE_RIDER", 3, 1, null, null, 0, false);
        assertDelay(service.classify(exactReady, noRiderEv, null, false, NOW), DelayReason.NO_AVAILABLE_RIDER, false);
        assertDelay(service.classify(lateReady, noRiderEv, null, false, NOW), DelayReason.NO_AVAILABLE_RIDER, true);

        // Past dispatch threshold WITHOUT no-rider evidence -> UNKNOWN (never fabricate NO_AVAILABLE_RIDER)
        assertDelay(service.classify(lateReady, OrderDelayEvidence.empty(), null, false, NOW), DelayReason.UNKNOWN, true);
    }

    @Test
    void ignoresHistoricalExpiredOfferAfterAssignmentAndSeparatesRedisOutageFromOfflineRider() {
        UUID riderId = UUID.randomUUID();
        Order assignedReady = order(OrderStatus.READY, riderId, NOW.minusSeconds(900), NOW.minusSeconds(890), NOW.minusSeconds(880), NOW.minusSeconds(700), null);
        OrderDelayEvidence assignedWithPastExpiry = new OrderDelayEvidence("COMPLETED", null, 3, 1, NOW.minusSeconds(100), null, 2, false);
        RiderLocationSnapshot online = new RiderLocationSnapshot(riderId, 16.5, 80.6, NOW.minusSeconds(5), true);
        RiderLocationSnapshot offline = new RiderLocationSnapshot(riderId, 16.5, 80.6, NOW.minusSeconds(90), false);

        // Historical expired offers MUST NOT override active assignment!
        assertDelay(service.classify(assignedReady, assignedWithPastExpiry, online, false, NOW), DelayReason.ON_TIME, false);

        // Redis outage -> UNKNOWN (never RIDER_OFFLINE)
        assertDelay(service.classify(assignedReady, assignedWithPastExpiry, null, true, NOW), DelayReason.UNKNOWN, false);

        // Genuinely stale rider -> RIDER_OFFLINE
        assertDelay(service.classify(assignedReady, assignedWithPastExpiry, offline, false, NOW), DelayReason.RIDER_OFFLINE, true);

        // Pickup delay boundary: 600s ok, 601s delayed
        OrderDelayEvidence assigned600 = new OrderDelayEvidence("COMPLETED", null, 1, 1, NOW.minusSeconds(600), null, 0, false);
        OrderDelayEvidence assigned601 = new OrderDelayEvidence("COMPLETED", null, 1, 1, NOW.minusSeconds(601), null, 0, false);
        assertDelay(service.classify(assignedReady, assigned600, online, false, NOW), DelayReason.ON_TIME, false);
        assertDelay(service.classify(assignedReady, assigned601, online, false, NOW), DelayReason.PICKUP_DELAY, true);
    }

    @Test
    void classifiesInTransitAndTerminalOrders() {
        UUID riderId = UUID.randomUUID();
        RiderLocationSnapshot online = new RiderLocationSnapshot(riderId, 16.5, 80.6, NOW.minusSeconds(5), true);
        Order picked1800 = order(OrderStatus.PICKED_UP, riderId, NOW.minusSeconds(2500), NOW.minusSeconds(2400), NOW.minusSeconds(2300), NOW.minusSeconds(2000), NOW.minusSeconds(1800));
        Order picked1801 = order(OrderStatus.PICKED_UP, riderId, NOW.minusSeconds(2500), NOW.minusSeconds(2400), NOW.minusSeconds(2300), NOW.minusSeconds(2000), NOW.minusSeconds(1801));

        assertDelay(service.classify(picked1800, OrderDelayEvidence.empty(), online, false, NOW), DelayReason.ON_TIME, false);
        assertDelay(service.classify(picked1801, OrderDelayEvidence.empty(), online, false, NOW), DelayReason.IN_TRANSIT_DELAY, true);
        assertDelay(service.classify(picked1800, OrderDelayEvidence.empty(), null, true, NOW), DelayReason.UNKNOWN, false);

        assertDelay(service.classify(order(OrderStatus.DELIVERED, riderId, NOW, NOW, NOW, NOW, NOW),
                OrderDelayEvidence.empty(), null, false, NOW), DelayReason.DELIVERED, false);
        assertDelay(service.classify(order(OrderStatus.CANCELLED, null, NOW, null, null, null, null),
                OrderDelayEvidence.empty(), null, false, NOW), DelayReason.CANCELLED, false);
    }

    @Test
    void validatesSlaProperties() {
        assertThatThrownBy(() -> new DelaySlaProperties(0, 180, 1200, 120, 600, 1800, 500).validate())
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new DelaySlaProperties(300, 180, 1200, 120, 600, 1800, 0).validate())
                .isInstanceOf(IllegalStateException.class);
    }

    private void assertDelay(DelayAssessment actual, DelayReason expectedReason, boolean expectedDelayed) {
        assertThat(actual.reason()).isEqualTo(expectedReason);
        assertThat(actual.isDelayed()).isEqualTo(expectedDelayed);
        assertThat(actual.assessedAt()).isEqualTo(NOW);
        assertThat(actual.evidenceSummary()).isNotBlank();
    }

    private Order order(
            OrderStatus status, UUID riderId, Instant createdAt, Instant paidAt,
            Instant acceptedAt, Instant readyAt, Instant pickedUpAt
    ) {
        return new Order(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), riderId,
                status, new BigDecimal("250.00"), paidAt,
                16.5062, 80.6480, 16.5332, 80.6480,
                createdAt, NOW, acceptedAt, readyAt, pickedUpAt,
                status == OrderStatus.DELIVERED ? NOW : null,
                status == OrderStatus.CANCELLED ? NOW : null,
                null, 1L
        );
    }
}
