package com.tomato.live.tracking.service;

import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.actor.repository.ActorRepository;
import com.tomato.live.auth.model.AuthenticatedActor;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.dispatch.event.OrderAssignedEvent;
import com.tomato.live.dispatch.event.OrderStatusChangedEvent;
import com.tomato.live.order.model.Order;
import com.tomato.live.order.model.OrderStatus;
import com.tomato.live.order.repository.OrderRepository;
import com.tomato.live.rider.model.RiderLocationSnapshot;
import com.tomato.live.rider.model.RiderLocationUpdatedEvent;
import com.tomato.live.rider.service.RiderLocationService;
import com.tomato.live.tracking.config.TrackingProperties;
import com.tomato.live.tracking.dto.TrackingSnapshot;
import com.tomato.live.tracking.model.TrackingEventMessage;
import com.tomato.live.tracking.service.TrackingSubscriptionRegistry.TrackedOrderState;
import com.tomato.live.tracking.service.TrackingSubscriptionRegistry.TrackingSubscriber;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class TrackingService {

    private static final Logger log = LoggerFactory.getLogger(TrackingService.class);

    private final OrderRepository orderRepository;
    private final ActorRepository actorRepository;
    private final RiderLocationService riderLocationService;
    private final TrackingSnapshotService snapshotService;
    private final TrackingSubscriptionRegistry registry;
    private final TrackingProperties properties;

    public TrackingService(
            OrderRepository orderRepository,
            ActorRepository actorRepository,
            RiderLocationService riderLocationService,
            TrackingSnapshotService snapshotService,
            TrackingSubscriptionRegistry registry,
            TrackingProperties properties
    ) {
        this.orderRepository = orderRepository;
        this.actorRepository = actorRepository;
        this.riderLocationService = riderLocationService;
        this.snapshotService = snapshotService;
        this.registry = registry;
        this.properties = properties;
    }

    public Order authorize(AuthenticatedActor actor, UUID orderId) {
        if (actor.role() != ActorRole.CUSTOMER) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only the owning customer can track an order");
        }

        Order authOrder = orderRepository.findById(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));
        if (!authOrder.customerId().equals(actor.id())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found");
        }
        return authOrder;
    }

    /**
     * Authorizes strictly BEFORE creating or committing an SseEmitter.
     * Registers in initializing state first so concurrent assignments/status changes
     * are buffered and reconciled with the initial snapshot.
     */
    public SseEmitter subscribe(AuthenticatedActor actor, UUID orderId, Instant jwtExpiresAt) {
        Order authOrder = authorize(actor, orderId);
        return subscribeAuthorized(actor, authOrder, jwtExpiresAt);
    }

    /**
     * Creates and attaches the SseEmitter for an already-authorized order.
     * Callers must set servlet response headers BEFORE invoking this method so
     * Tomcat's non-thread-safe MimeHeaders are never mutated concurrently by the
     * background SSE delivery executor.
     */
    public SseEmitter subscribeAuthorized(AuthenticatedActor actor, Order authOrder, Instant jwtExpiresAt) {
        UUID orderId = authOrder.id();
        Instant now = Instant.now();
        long remainingJwtMs = jwtExpiresAt == null
                ? properties.sseTimeoutMs()
                : Math.max(1L, jwtExpiresAt.toEpochMilli() - now.toEpochMilli());
        long effectiveTimeoutMs = Math.min(properties.sseTimeoutMs(), remainingJwtMs);

        TrackingSubscriber subscriber = registry.register(orderId, actor.id(), jwtExpiresAt, effectiveTimeoutMs);
        try {
            // Re-read authoritative order AFTER registration so concurrent assignments cannot be missed.
            Order freshOrder = orderRepository.findById(orderId).orElse(authOrder);
            TrackingSnapshot snapshot = snapshotService.buildSnapshot(freshOrder, Instant.now());
            Instant locAt = snapshot.rider_location() == null ? null : snapshot.rider_location().updated_at();
            registry.attachInitialStateAndFlush(subscriber, freshOrder, snapshot, locAt);
            return subscriber.emitter();
        } catch (RuntimeException ex) {
            registry.remove(subscriber);
            throw ex;
        }
    }

    public void onOrderAssigned(OrderAssignedEvent event) {
        if (!registry.hasSubscribers(event.orderId())) {
            return;
        }
        orderRepository.findById(event.orderId()).ifPresent(order -> {
            TrackedOrderState state = registry.putOrUpdateOrderState(order);
            if (!state.isTerminal()) {
                registry.bindRiderToOrder(event.riderId(), event.orderId());
            }
            Instant now = Instant.now();
            TrackingSnapshot snapshot = snapshotService.buildSnapshot(order, now);
            state.updateOnlineState(
                    snapshot.rider_online(),
                    snapshot.rider_location() == null ? null : snapshot.rider_location().updated_at()
            );
            registry.publish(event.orderId(), new TrackingEventMessage(
                    "rider_assigned",
                    event.orderId() + "-v" + order.version() + "-assigned",
                    snapshot,
                    false,
                    false
            ));
        });
    }

    public void onOrderStatusChanged(OrderStatusChangedEvent event) {
        if (!registry.hasSubscribers(event.orderId())) {
            return;
        }
        orderRepository.findById(event.orderId()).ifPresent(order -> {
            TrackedOrderState state = registry.putOrUpdateOrderState(order);
            Instant now = Instant.now();
            TrackingSnapshot snapshot = snapshotService.buildSnapshot(order, now);
            boolean terminal = order.status().isTerminal();
            String eventName = switch (order.status()) {
                case DELIVERED -> "delivered";
                case CANCELLED -> "cancelled";
                default -> "status";
            };
            if (terminal && order.assignedRiderId() != null) {
                registry.unbindRiderFromOrder(order.assignedRiderId(), order.id());
            }
            registry.publish(event.orderId(), new TrackingEventMessage(
                    eventName,
                    event.orderId() + "-v" + order.version() + "-" + eventName,
                    snapshot,
                    terminal,
                    false
            ));
        });
    }

    public void onRiderLocationUpdated(RiderLocationUpdatedEvent event) {
        // Zero SQL queries when this rider has no actively tracked orders!
        Set<UUID> trackedOrders = registry.getTrackedOrderIdsForRider(event.riderId());
        if (trackedOrders.isEmpty()) {
            return;
        }
        RiderLocationSnapshot loc = new RiderLocationSnapshot(
                event.riderId(),
                event.lat(),
                event.lng(),
                event.updatedAt(),
                true
        );
        Instant now = Instant.now();
        for (UUID orderId : trackedOrders) {
            Optional<TrackedOrderState> stateOpt = registry.getOrderState(orderId);
            if (stateOpt.isEmpty() || stateOpt.get().isTerminal()) {
                registry.unbindRiderFromOrder(event.riderId(), orderId);
                continue;
            }
            TrackedOrderState state = stateOpt.get();
            Boolean prevOnline = state.lastOnline();
            boolean recoveredOnline = Boolean.FALSE.equals(prevOnline);
            state.updateOnlineState(true, event.updatedAt());

            TrackingSnapshot snapshot = snapshotService.buildSnapshotWithLocation(state.order(), loc, false, now);
            String eventName = recoveredOnline ? "rider_online" : "location";
            registry.publish(orderId, new TrackingEventMessage(
                    eventName,
                    orderId + "-loc-" + event.updatedAt().toEpochMilli(),
                    snapshot,
                    false,
                    !recoveredOnline
            ));
        }
    }

    public void sendHeartbeats() {
        for (TrackingSubscriber sub : registry.allSubscribers()) {
            registry.queueHeartbeat(sub);
        }
    }

    public void reconcileActiveSubscriptions() {
        Instant now = Instant.now();
        List<TrackingSubscriber> subs = registry.allSubscribers();
        if (subs.isEmpty()) {
            return;
        }

        // 1. Close expired JWT subscriptions and batch-check actor active flags.
        List<UUID> customerIds = new ArrayList<>();
        for (TrackingSubscriber sub : subs) {
            if (sub.jwtExpiresAt() != null && !sub.jwtExpiresAt().isAfter(now)) {
                registry.closeSubscriber(sub);
            } else {
                customerIds.add(sub.customerId());
            }
        }
        if (!customerIds.isEmpty()) {
            Set<UUID> activeIds = actorRepository.findActiveActorIds(customerIds);
            for (TrackingSubscriber sub : registry.allSubscribers()) {
                if (!activeIds.contains(sub.customerId())) {
                    registry.closeSubscriber(sub);
                }
            }
        }

        // 2. Detect online -> offline transitions for actively tracked riders without duplicate events.
        Map<UUID, Optional<RiderLocationSnapshot>> riderCache = new HashMap<>();
        for (UUID orderId : registry.activeOrderIds()) {
            Optional<TrackedOrderState> stateOpt = registry.getOrderState(orderId);
            if (stateOpt.isEmpty() || stateOpt.get().isTerminal()) {
                continue;
            }
            TrackedOrderState state = stateOpt.get();
            Order order = state.order();
            UUID riderId = order.assignedRiderId();
            if (riderId == null || order.status() == OrderStatus.DELIVERED || order.status() == OrderStatus.CANCELLED) {
                continue;
            }
            Optional<RiderLocationSnapshot> locOpt;
            try {
                locOpt = riderCache.computeIfAbsent(riderId, riderLocationService::getLatestRiderLocation);
            } catch (ApiException ex) {
                log.debug("Redis unavailable during tracking reconciliation: {}", ex.getCode());
                continue;
            }
            RiderLocationSnapshot loc = locOpt.orElse(null);
            boolean onlineNow = loc != null && loc.online();
            Boolean prevOnline = state.lastOnline();
            if (!onlineNow && !Boolean.FALSE.equals(prevOnline)) {
                state.updateOnlineState(false, loc == null ? null : loc.updatedAt());
                TrackingSnapshot offlineSnap = snapshotService.buildSnapshotWithLocation(order, loc, false, now);
                registry.publish(orderId, new TrackingEventMessage(
                        "rider_offline",
                        orderId + "-offline-" + now.toEpochMilli(),
                        offlineSnap,
                        false,
                        false
                ));
            }
        }
    }
}
