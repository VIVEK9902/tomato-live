package com.tomato.live.support.service;

import com.tomato.live.order.model.Order;
import com.tomato.live.support.model.DelayAssessment;
import com.tomato.live.support.model.DelayReason;
import com.tomato.live.support.service.OrderSupportSnapshotService.SupportSnapshot;
import com.tomato.live.tracking.model.EtaResult;
import org.springframework.stereotype.Service;

/**
 * Deterministic, template-based grounded answer builder.
 * Guarantees the API never invents statuses, ETAs, rider identities, traffic,
 * weather, or mutation confirmations regardless of what the LLM outputs.
 */
@Service
public class GroundedAnswerService {

    public String render(String selectedTool, SupportSnapshot snapshot) {
        if (SupportToolRegistry.TOOL_CLASSIFY_DELAY.equals(selectedTool)) {
            return renderDelayAnswer(snapshot);
        }
        return renderStatusOrEtaAnswer(snapshot);
    }

    private String renderStatusOrEtaAnswer(SupportSnapshot snapshot) {
        Order order = snapshot.order();
        EtaResult eta = snapshot.eta();
        boolean online = snapshot.riderLocation() != null && snapshot.riderLocation().online();

        return switch (order.status()) {
            case PLACED -> order.isPaid()
                    ? "Your payment has been confirmed. The restaurant has not accepted your order yet."
                    : "Your order has been placed and is waiting for payment confirmation.";
            case ACCEPTED -> "The restaurant has accepted your order and is preparing your food. An ETA will be available once a rider is assigned.";
            case READY -> {
                if (order.assignedRiderId() == null) {
                    if (snapshot.delay().reason() == DelayReason.OFFER_TIMEOUT) {
                        yield "Your food is ready, and we are offering it to another nearby rider because an earlier offer expired.";
                    }
                    yield "Your food is ready. We are looking for an available delivery rider nearby.";
                }
                if (snapshot.storeUnavailable()) {
                    yield "A rider has been assigned and pickup is pending. Live location and ETA are temporarily unavailable.";
                }
                if (!online) {
                    yield "Your order is ready and a rider has been assigned, but the rider's latest location is temporarily unavailable so an ETA cannot be provided right now.";
                }
                if (eta.etaAvailable() && eta.etaSeconds() != null) {
                    yield "A rider has been assigned and is heading to the restaurant to collect your order. " + formatEta(eta.etaSeconds());
                }
                yield "A rider has been assigned and pickup is pending.";
            }
            case PICKED_UP -> {
                if (snapshot.storeUnavailable() || !online) {
                    yield "Your order has been picked up and is still active, but the rider's latest location is temporarily unavailable so an ETA cannot be provided right now.";
                }
                if (eta.etaAvailable() && eta.etaSeconds() != null) {
                    yield "Your order has been picked up and is on its way. " + formatEta(eta.etaSeconds());
                }
                yield "Your order has been picked up and is on its way. An ETA is not currently available.";
            }
            case DELIVERED -> "Your order has been delivered.";
            case CANCELLED -> "Your order has been cancelled.";
        };
    }

    private String renderDelayAnswer(SupportSnapshot snapshot) {
        DelayAssessment delay = snapshot.delay();
        return switch (delay.reason()) {
            case DELIVERED -> "Your order has already been delivered.";
            case CANCELLED -> "Your order has been cancelled.";
            case PAYMENT_PENDING -> delay.isDelayed()
                    ? "Your order is waiting for payment confirmation for " + formatElapsed(delay.elapsedSeconds()) + "."
                    : "Your order has been placed and is waiting for payment confirmation.";
            case RESTAURANT_ACCEPTANCE_DELAY ->
                    "Your payment is confirmed, but the restaurant has not accepted the order yet after " + formatElapsed(delay.elapsedSeconds()) + ".";
            case RESTAURANT_PREPARATION_DELAY ->
                    "The restaurant is still preparing your order after " + formatElapsed(delay.elapsedSeconds()) + ", which exceeds the expected preparation window.";
            case NO_AVAILABLE_RIDER -> delay.isDelayed()
                    ? "Your food is ready, but no eligible delivery rider has been available nearby for " + formatElapsed(delay.elapsedSeconds()) + "."
                    : "Your food is ready. Dispatch has not found an eligible rider nearby yet.";
            case OFFER_TIMEOUT ->
                    "Your food is ready, but earlier delivery offers expired before a rider accepted. We are searching for another nearby rider.";
            case RIDER_OFFLINE ->
                    "Your order is still active, but the assigned rider's latest location is temporarily unavailable (stale for 60 seconds or more).";
            case PICKUP_DELAY ->
                    "A rider has been assigned, but pickup is still pending after " + formatElapsed(delay.elapsedSeconds()) + ".";
            case IN_TRANSIT_DELAY ->
                    "Your order has been picked up and has been in transit for " + formatElapsed(delay.elapsedSeconds()) + ", which exceeds the expected delivery window.";
            case ON_TIME -> {
                String base = renderStatusOrEtaAnswer(snapshot);
                yield base + " It is currently within the expected window.";
            }
            case UNKNOWN -> snapshot.storeUnavailable()
                    ? "Your order is " + snapshot.order().status().name() + ", but live location data is temporarily unavailable so the delay status cannot be fully verified."
                    : (delay.isDelayed()
                            ? "Your order is waiting in " + snapshot.order().status().name() + " longer than expected, and we do not have enough evidence to specify a more precise cause."
                            : "Your order is currently in " + snapshot.order().status().name() + ", and there is not enough evidence to report a delay.");
        };
    }

    private static String formatEta(long etaSeconds) {
        if (etaSeconds < 60) {
            return "Estimated arrival is less than 1 minute.";
        }
        long minutes = Math.max(1L, Math.round(etaSeconds / 60.0));
        return minutes == 1
                ? "Estimated arrival is approximately 1 minute."
                : "Estimated arrival is approximately " + minutes + " minutes.";
    }

    private static String formatElapsed(Long elapsedSeconds) {
        if (elapsedSeconds == null || elapsedSeconds < 60) {
            long secs = elapsedSeconds == null ? 0L : elapsedSeconds;
            return secs + " seconds";
        }
        long minutes = elapsedSeconds / 60;
        return minutes == 1 ? "about 1 minute" : "about " + minutes + " minutes";
    }
}
