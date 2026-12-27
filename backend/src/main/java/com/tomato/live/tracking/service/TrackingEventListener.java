package com.tomato.live.tracking.service;

import com.tomato.live.dispatch.event.OrderAssignedEvent;
import com.tomato.live.dispatch.event.OrderStatusChangedEvent;
import com.tomato.live.rider.model.RiderLocationUpdatedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Plain @EventListener (NOT @TransactionalEventListener) because:
 * - OrderAssignedEvent is published by OfferAcceptanceService AFTER TransactionTemplate commits.
 * - OrderStatusChangedEvent is published by OrderService inside TransactionSynchronization.afterCommit.
 * - RiderLocationUpdatedEvent is published by RiderLocationService AFTER Redis Lua succeeds.
 */
@Component
public class TrackingEventListener {

    private final TrackingService trackingService;

    public TrackingEventListener(TrackingService trackingService) {
        this.trackingService = trackingService;
    }

    @EventListener
    public void onOrderAssigned(OrderAssignedEvent event) {
        trackingService.onOrderAssigned(event);
    }

    @EventListener
    public void onOrderStatusChanged(OrderStatusChangedEvent event) {
        trackingService.onOrderStatusChanged(event);
    }

    @EventListener
    public void onRiderLocationUpdated(RiderLocationUpdatedEvent event) {
        trackingService.onRiderLocationUpdated(event);
    }
}
