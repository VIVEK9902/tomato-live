package com.tomato.live.support.service;

import com.tomato.live.order.model.Order;
import com.tomato.live.rider.model.RiderLocationSnapshot;
import com.tomato.live.support.config.DelaySlaProperties;
import com.tomato.live.support.model.DelayAssessment;
import com.tomato.live.support.model.DelayReason;
import com.tomato.live.support.model.OrderDelayEvidence;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;

/**
 * Deterministic operational delay classifier.
 *
 * Precedence:
 * 1. Terminal orders (DELIVERED, CANCELLED) -> never delayed.
 * 2. PLACED unpaid -> PAYMENT_PENDING (delayed iff elapsed from created_at > paymentWaitThresholdSeconds).
 * 3. PLACED paid -> RESTAURANT_ACCEPTANCE_DELAY if elapsed from paid_at > restaurantAcceptanceThresholdSeconds, else ON_TIME.
 * 4. ACCEPTED -> RESTAURANT_PREPARATION_DELAY if elapsed from accepted_at > preparationThresholdSeconds, else ON_TIME.
 * 5. READY unassigned:
 *    - OFFER_TIMEOUT if offer(s) actually expired and no live pending offer exists.
 *    - NO_AVAILABLE_RIDER if dispatch recorded NO_ELIGIBLE_RIDER or ROUND_EXHAUSTED (delayed once elapsed > dispatchDelayThresholdSeconds).
 *    - UNKNOWN if elapsed from ready_at > dispatchDelayThresholdSeconds without no-rider evidence.
 *    - ON_TIME otherwise.
 * 6. READY assigned (historical expired offers ignored once assigned):
 *    - UNKNOWN if location store unavailable (never conflated with rider silence).
 *    - RIDER_OFFLINE if assigned rider location is missing or stale (>= 60s).
 *    - PICKUP_DELAY if elapsed from assigned_at > pickupDelayThresholdSeconds.
 *    - ON_TIME otherwise.
 * 7. PICKED_UP:
 *    - IN_TRANSIT_DELAY if elapsed from picked_up_at > inTransitDelayThresholdSeconds.
 *    - UNKNOWN if location store unavailable.
 *    - RIDER_OFFLINE if rider location is missing or stale.
 *    - ON_TIME otherwise.
 */
@Service
public class DelayClassificationService {

    private static final Set<String> NO_RIDER_ERROR_CODES = Set.of("NO_ELIGIBLE_RIDER", "ROUND_EXHAUSTED");

    private final DelaySlaProperties sla;

    public DelayClassificationService(DelaySlaProperties sla) {
        this.sla = sla;
    }

    public DelayAssessment classify(
            Order order,
            OrderDelayEvidence evidence,
            RiderLocationSnapshot riderLocation,
            boolean storeUnavailable,
            Instant now
    ) {
        OrderDelayEvidence ev = evidence == null ? OrderDelayEvidence.empty() : evidence;
        return switch (order.status()) {
            case DELIVERED -> new DelayAssessment(
                    DelayReason.DELIVERED,
                    false,
                    null,
                    null,
                    "Order has been delivered.",
                    now
            );
            case CANCELLED -> new DelayAssessment(
                    DelayReason.CANCELLED,
                    false,
                    null,
                    null,
                    "Order has been cancelled.",
                    now
            );
            case PLACED -> classifyPlaced(order, now);
            case ACCEPTED -> classifyAccepted(order, now);
            case READY -> order.assignedRiderId() == null
                    ? classifyReadyUnassigned(order, ev, now)
                    : classifyReadyAssigned(order, ev, riderLocation, storeUnavailable, now);
            case PICKED_UP -> classifyPickedUp(order, riderLocation, storeUnavailable, now);
        };
    }

    private DelayAssessment classifyPlaced(Order order, Instant now) {
        if (!order.isPaid()) {
            long elapsed = elapsedSeconds(order.createdAt(), now);
            long threshold = sla.paymentWaitThresholdSeconds();
            boolean delayed = elapsed > threshold;
            return new DelayAssessment(
                    DelayReason.PAYMENT_PENDING,
                    delayed,
                    elapsed,
                    threshold,
                    delayed
                            ? "Payment has not been confirmed within the waiting window."
                            : "Waiting for payment confirmation.",
                    now
            );
        }
        long elapsed = elapsedSeconds(order.paidAt(), now);
        long threshold = sla.restaurantAcceptanceThresholdSeconds();
        if (elapsed > threshold) {
            return new DelayAssessment(
                    DelayReason.RESTAURANT_ACCEPTANCE_DELAY,
                    true,
                    elapsed,
                    threshold,
                    "Paid order is awaiting restaurant acceptance beyond the threshold.",
                    now
            );
        }
        return new DelayAssessment(
                DelayReason.ON_TIME,
                false,
                elapsed,
                threshold,
                "Paid order is within the restaurant acceptance window.",
                now
        );
    }

    private DelayAssessment classifyAccepted(Order order, Instant now) {
        if (order.acceptedAt() == null) {
            return new DelayAssessment(
                    DelayReason.UNKNOWN,
                    false,
                    null,
                    sla.preparationThresholdSeconds(),
                    "Missing restaurant acceptance timestamp.",
                    now
            );
        }
        long elapsed = elapsedSeconds(order.acceptedAt(), now);
        long threshold = sla.preparationThresholdSeconds();
        if (elapsed > threshold) {
            return new DelayAssessment(
                    DelayReason.RESTAURANT_PREPARATION_DELAY,
                    true,
                    elapsed,
                    threshold,
                    "Order remains in preparation beyond the threshold.",
                    now
            );
        }
        return new DelayAssessment(
                DelayReason.ON_TIME,
                false,
                elapsed,
                threshold,
                "Order is within the preparation window.",
                now
        );
    }

    private DelayAssessment classifyReadyUnassigned(Order order, OrderDelayEvidence ev, Instant now) {
        long elapsed = order.readyAt() == null ? 0L : elapsedSeconds(order.readyAt(), now);
        long threshold = sla.dispatchDelayThresholdSeconds();

        if (ev.expiredOfferCount() > 0 && !ev.hasPendingOffer()) {
            return new DelayAssessment(
                    DelayReason.OFFER_TIMEOUT,
                    true,
                    elapsed,
                    threshold,
                    "One or more rider offers expired before acceptance.",
                    now
            );
        }

        if (ev.dispatchLastErrorCode() != null && NO_RIDER_ERROR_CODES.contains(ev.dispatchLastErrorCode())) {
            boolean delayed = elapsed > threshold;
            return new DelayAssessment(
                    DelayReason.NO_AVAILABLE_RIDER,
                    delayed,
                    elapsed,
                    threshold,
                    delayed
                            ? "Dispatch found no eligible rider within the threshold."
                            : "Dispatch has not found an eligible rider yet.",
                    now
            );
        }

        if ("LOCATION_STORE_UNAVAILABLE".equals(ev.dispatchLastErrorCode())) {
            return new DelayAssessment(
                    DelayReason.UNKNOWN,
                    elapsed > threshold,
                    elapsed,
                    threshold,
                    "Dispatch is retrying because the location store is temporarily unavailable.",
                    now
            );
        }

        if (elapsed > threshold) {
            return new DelayAssessment(
                    DelayReason.UNKNOWN,
                    true,
                    elapsed,
                    threshold,
                    "Order is waiting for rider assignment beyond the threshold without no-rider error evidence.",
                    now
            );
        }

        return new DelayAssessment(
                DelayReason.ON_TIME,
                false,
                elapsed,
                threshold,
                "Order is awaiting nearby rider assignment within the dispatch window.",
                now
        );
    }

    private DelayAssessment classifyReadyAssigned(
            Order order,
            OrderDelayEvidence ev,
            RiderLocationSnapshot riderLocation,
            boolean storeUnavailable,
            Instant now
    ) {
        Instant assignedAt = ev.assignedAt() != null ? ev.assignedAt() : order.readyAt();
        long elapsed = assignedAt == null ? 0L : elapsedSeconds(assignedAt, now);
        long threshold = sla.pickupDelayThresholdSeconds();

        if (storeUnavailable) {
            return new DelayAssessment(
                    DelayReason.UNKNOWN,
                    elapsed > threshold,
                    elapsed,
                    threshold,
                    "Location store is temporarily unavailable; rider presence cannot be verified.",
                    now
            );
        }

        if (riderLocation == null || !riderLocation.online()) {
            return new DelayAssessment(
                    DelayReason.RIDER_OFFLINE,
                    true,
                    elapsed,
                    threshold,
                    riderLocation == null
                            ? "Assigned rider has no active location snapshot."
                            : "Assigned rider location is stale (>= 60s).",
                    now
            );
        }

        if (elapsed > threshold) {
            return new DelayAssessment(
                    DelayReason.PICKUP_DELAY,
                    true,
                    elapsed,
                    threshold,
                    "Assigned rider has not picked up the ready order within the threshold.",
                    now
            );
        }

        return new DelayAssessment(
                DelayReason.ON_TIME,
                false,
                elapsed,
                threshold,
                "Rider is assigned and pickup is within the expected window.",
                now
        );
    }

    private DelayAssessment classifyPickedUp(
            Order order,
            RiderLocationSnapshot riderLocation,
            boolean storeUnavailable,
            Instant now
    ) {
        long threshold = sla.inTransitDelayThresholdSeconds();
        Long elapsed = order.pickedUpAt() == null ? null : elapsedSeconds(order.pickedUpAt(), now);

        if (elapsed != null && elapsed > threshold) {
            return new DelayAssessment(
                    DelayReason.IN_TRANSIT_DELAY,
                    true,
                    elapsed,
                    threshold,
                    "Order has been in transit beyond the configured delivery window.",
                    now
            );
        }

        if (storeUnavailable) {
            return new DelayAssessment(
                    DelayReason.UNKNOWN,
                    false,
                    elapsed,
                    threshold,
                    "Location store is temporarily unavailable; rider presence cannot be verified.",
                    now
            );
        }

        if (riderLocation == null || !riderLocation.online()) {
            return new DelayAssessment(
                    DelayReason.RIDER_OFFLINE,
                    true,
                    elapsed,
                    threshold,
                    riderLocation == null
                            ? "Assigned rider has no active location snapshot."
                            : "Assigned rider location is stale (>= 60s).",
                    now
            );
        }

        return new DelayAssessment(
                DelayReason.ON_TIME,
                false,
                elapsed,
                threshold,
                "Order is in transit within the expected delivery window.",
                now
        );
    }

    private static long elapsedSeconds(Instant start, Instant now) {
        if (start == null || now == null) {
            return 0L;
        }
        return Math.max(0L, Duration.between(start, now).getSeconds());
    }
}
