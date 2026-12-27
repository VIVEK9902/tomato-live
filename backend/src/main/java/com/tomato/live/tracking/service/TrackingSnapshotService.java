package com.tomato.live.tracking.service;

import com.tomato.live.common.error.ApiException;
import com.tomato.live.order.model.Order;
import com.tomato.live.rider.model.RiderLocationSnapshot;
import com.tomato.live.rider.service.RiderLocationService;
import com.tomato.live.tracking.dto.TrackingSnapshot;
import com.tomato.live.tracking.dto.TrackingSnapshot.RiderCoords;
import com.tomato.live.tracking.model.EtaResult;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Optional;

/**
 * Builds consistent tracking snapshots from an authoritative Order and latest Redis location.
 * Never exposes live rider coordinates once an order is terminal (DELIVERED/CANCELLED).
 */
@Service
public class TrackingSnapshotService {

    private final RiderLocationService riderLocationService;
    private final EtaService etaService;

    public TrackingSnapshotService(RiderLocationService riderLocationService, EtaService etaService) {
        this.riderLocationService = riderLocationService;
        this.etaService = etaService;
    }

    public TrackingSnapshot buildSnapshot(Order order, Instant now) {
        if (order.status().isTerminal()) {
            EtaResult eta = etaService.estimate(order, null, now, false);
            return new TrackingSnapshot(
                    order.id().toString(),
                    order.status().name(),
                    order.version(),
                    order.assignedRiderId() == null ? null : order.assignedRiderId().toString(),
                    null,
                    null,
                    false,
                    eta.etaSeconds(),
                    eta.estimatedDeliveryAt(),
                    eta.etaAvailable(),
                    eta.unavailableReason(),
                    now
            );
        }

        if (order.assignedRiderId() == null) {
            EtaResult eta = etaService.estimate(order, null, now, false);
            return new TrackingSnapshot(
                    order.id().toString(),
                    order.status().name(),
                    order.version(),
                    null,
                    null,
                    null,
                    false,
                    eta.etaSeconds(),
                    eta.estimatedDeliveryAt(),
                    eta.etaAvailable(),
                    eta.unavailableReason(),
                    now
            );
        }

        boolean storeUnavailable = false;
        RiderLocationSnapshot loc = null;
        try {
            Optional<RiderLocationSnapshot> snap = riderLocationService.getLatestRiderLocation(order.assignedRiderId());
            loc = snap.orElse(null);
        } catch (ApiException ex) {
            storeUnavailable = true;
        }
        return buildSnapshotWithLocation(order, loc, storeUnavailable, now);
    }

    public TrackingSnapshot buildSnapshotWithLocation(
            Order order,
            RiderLocationSnapshot loc,
            boolean storeUnavailable,
            Instant now
    ) {
        if (order.status().isTerminal()) {
            EtaResult eta = etaService.estimate(order, null, now, false);
            return new TrackingSnapshot(
                    order.id().toString(),
                    order.status().name(),
                    order.version(),
                    order.assignedRiderId() == null ? null : order.assignedRiderId().toString(),
                    null,
                    null,
                    false,
                    eta.etaSeconds(),
                    eta.estimatedDeliveryAt(),
                    eta.etaAvailable(),
                    eta.unavailableReason(),
                    now
            );
        }

        EtaResult eta = etaService.estimate(order, loc, now, storeUnavailable);
        Boolean riderOnline = (loc == null) ? (storeUnavailable ? null : Boolean.FALSE) : Boolean.valueOf(loc.online());
        boolean stale = (loc != null && !loc.online());
        RiderCoords coords = (loc == null || !loc.online())
                ? null
                : new RiderCoords(loc.lat(), loc.lng(), loc.updatedAt());

        return new TrackingSnapshot(
                order.id().toString(),
                order.status().name(),
                order.version(),
                order.assignedRiderId() == null ? null : order.assignedRiderId().toString(),
                coords,
                riderOnline,
                stale,
                eta.etaSeconds(),
                eta.estimatedDeliveryAt(),
                eta.etaAvailable(),
                eta.unavailableReason(),
                now
        );
    }
}
