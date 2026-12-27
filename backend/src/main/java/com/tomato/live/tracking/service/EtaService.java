package com.tomato.live.tracking.service;

import com.tomato.live.order.model.Order;
import com.tomato.live.order.model.OrderStatus;
import com.tomato.live.rider.model.RiderLocationSnapshot;
import com.tomato.live.tracking.config.TrackingProperties;
import com.tomato.live.tracking.model.EtaResult;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * Shared approximate ETA calculator reused by SSE tracking, GET /api/orders/{id},
 * and future Phase 10 AI support. Uses Haversine distance × road-distance factor
 * at a constant assumed average speed (no live traffic/navigation data).
 */
@Service
public class EtaService {

    private final TrackingProperties properties;

    public EtaService(TrackingProperties properties) {
        this.properties = properties;
    }

    public EtaResult estimate(Order order, RiderLocationSnapshot riderLocation, Instant now) {
        return estimate(order, riderLocation, now, false);
    }

    public EtaResult estimate(Order order, RiderLocationSnapshot riderLocation, Instant now, boolean storeUnavailable) {
        OrderStatus status = order.status();
        return switch (status) {
            case PLACED -> EtaResult.unavailable("ORDER_NOT_ACCEPTED");
            case ACCEPTED -> EtaResult.unavailable("PREPARING");
            case CANCELLED -> EtaResult.unavailable("ORDER_CANCELLED");
            case DELIVERED -> EtaResult.delivered(order.deliveredAt() != null ? order.deliveredAt() : now);
            case READY -> {
                if (order.assignedRiderId() == null) {
                    yield EtaResult.unavailable("AWAITING_RIDER");
                }
                if (storeUnavailable || riderLocation == null) {
                    yield EtaResult.unavailable("LOCATION_UNAVAILABLE");
                }
                if (!riderLocation.online()) {
                    yield EtaResult.unavailable("RIDER_LOCATION_STALE");
                }
                double riderToRest = GeoDistanceCalculator.haversineKm(
                        riderLocation.lat(), riderLocation.lng(),
                        order.pickupLatitude(), order.pickupLongitude()
                );
                double restToDest = GeoDistanceCalculator.haversineKm(
                        order.pickupLatitude(), order.pickupLongitude(),
                        order.deliveryLatitude(), order.deliveryLongitude()
                );
                yield computeTravelEta(riderToRest + restToDest, properties.etaPickupHandlingSeconds(), now);
            }
            case PICKED_UP -> {
                if (storeUnavailable || riderLocation == null) {
                    yield EtaResult.unavailable("LOCATION_UNAVAILABLE");
                }
                if (!riderLocation.online()) {
                    yield EtaResult.unavailable("RIDER_LOCATION_STALE");
                }
                double riderToDest = GeoDistanceCalculator.haversineKm(
                        riderLocation.lat(), riderLocation.lng(),
                        order.deliveryLatitude(), order.deliveryLongitude()
                );
                yield computeTravelEta(riderToDest, 0, now);
            }
        };
    }

    private EtaResult computeTravelEta(double straightLineKm, int handlingSeconds, Instant now) {
        double adjustedKm = straightLineKm * properties.etaRoadDistanceFactor();
        double travelSeconds = (adjustedKm / properties.etaAverageSpeedKmph()) * 3600.0;
        long totalSeconds = Math.max(0L, Math.round(travelSeconds) + handlingSeconds);
        return new EtaResult(totalSeconds, true, now.plusSeconds(totalSeconds), null);
    }
}
