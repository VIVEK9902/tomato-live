package com.tomato.live.tracking.service;

import com.tomato.live.common.error.ApiException;
import com.tomato.live.order.model.Order;
import com.tomato.live.tracking.config.TrackingProperties;
import com.tomato.live.tracking.dto.TrackingSnapshot;
import com.tomato.live.tracking.model.TrackingEventMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thread-safe single-instance SSE subscription registry.
 * - Multiple concurrent tabs per order are independent.
 * - Multiple orders per rider are indexed separately (no cross-order leakage).
 * - Outbound writes run exclusively on a bounded executor, serialized per subscriber,
 *   coalescing redundant location pings while never dropping lifecycle or terminal events.
 */
@Component
public class TrackingSubscriptionRegistry {

    private static final Logger log = LoggerFactory.getLogger(TrackingSubscriptionRegistry.class);
    private static final int MAX_BUFFERED_INIT_EVENTS = 64;
    private static final int MAX_PENDING_DELIVERY_EVENTS = 64;

    public static final class TrackedOrderState {
        private volatile Order order;
        private volatile Boolean lastOnline;
        private volatile Instant lastLocationUpdatedAt;
        private volatile boolean terminal;

        TrackedOrderState(Order order) {
            this.order = order;
            this.terminal = order.status().isTerminal();
        }

        public Order order() {
            return order;
        }

        public Boolean lastOnline() {
            return lastOnline;
        }

        public Instant lastLocationUpdatedAt() {
            return lastLocationUpdatedAt;
        }

        public boolean isTerminal() {
            return terminal;
        }

        void updateOrder(Order updated) {
            if (updated.version() >= this.order.version()) {
                this.order = updated;
                if (updated.status().isTerminal()) {
                    this.terminal = true;
                }
            }
        }

        void updateOnlineState(Boolean online, Instant locationAt) {
            this.lastOnline = online;
            if (locationAt != null && (this.lastLocationUpdatedAt == null || !locationAt.isBefore(this.lastLocationUpdatedAt))) {
                this.lastLocationUpdatedAt = locationAt;
            }
        }
    }

    public static final class TrackingSubscriber {
        private final UUID subscriptionId = UUID.randomUUID();
        private final UUID orderId;
        private final UUID customerId;
        private final Instant jwtExpiresAt;
        private final SseEmitter emitter;

        private final Object queueLock = new Object();
        private boolean initializing = true;
        private final Deque<TrackingEventMessage> initBuffer = new ArrayDeque<>();
        private final Deque<TrackingEventMessage> outboundQueue = new ArrayDeque<>();
        private boolean heartbeatPending = false;
        private boolean draining = false;
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private long lastOrderVersion = -1L;
        private Instant lastLocationAt = null;
        private boolean terminalQueued = false;

        TrackingSubscriber(UUID orderId, UUID customerId, Instant jwtExpiresAt, SseEmitter emitter) {
            this.orderId = orderId;
            this.customerId = customerId;
            this.jwtExpiresAt = jwtExpiresAt;
            this.emitter = emitter;
        }

        public UUID subscriptionId() {
            return subscriptionId;
        }

        public UUID orderId() {
            return orderId;
        }

        public UUID customerId() {
            return customerId;
        }

        public Instant jwtExpiresAt() {
            return jwtExpiresAt;
        }

        public SseEmitter emitter() {
            return emitter;
        }

        public boolean isClosed() {
            return closed.get();
        }
    }

    private final TrackingProperties properties;
    private final ExecutorService deliveryExecutor;

    private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<TrackingSubscriber>> subscribersByOrder = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Set<UUID>> ordersByRider = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, TrackedOrderState> orderStates = new ConcurrentHashMap<>();
    private final AtomicInteger totalSubscribers = new AtomicInteger(0);

    public TrackingSubscriptionRegistry(
            TrackingProperties properties,
            @Qualifier("trackingDeliveryExecutor") ExecutorService deliveryExecutor
    ) {
        this.properties = properties;
        this.deliveryExecutor = deliveryExecutor;
    }

    public TrackingSubscriber register(UUID orderId, UUID customerId, Instant jwtExpiresAt, long timeoutMs) {
        int currentTotal = totalSubscribers.incrementAndGet();
        if (currentTotal > properties.maxSubscribersTotal()) {
            totalSubscribers.decrementAndGet();
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TRACKING_CAPACITY_REACHED", "Tracking capacity reached");
        }

        SseEmitter emitter = new SseEmitter(timeoutMs);
        TrackingSubscriber subscriber = new TrackingSubscriber(orderId, customerId, jwtExpiresAt, emitter);

        boolean[] added = {false};
        subscribersByOrder.compute(orderId, (k, existing) -> {
            CopyOnWriteArrayList<TrackingSubscriber> list =
                    existing != null ? existing : new CopyOnWriteArrayList<>();
            if (list.size() >= properties.maxSubscribersPerOrder()) {
                return existing;
            }
            list.add(subscriber);
            added[0] = true;
            return list;
        });
        if (!added[0]) {
            totalSubscribers.decrementAndGet();
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_SUBSCRIPTIONS", "Too many active streams for this order");
        }

        emitter.onCompletion(() -> remove(subscriber));
        emitter.onTimeout(() -> {
            remove(subscriber);
            safeComplete(emitter);
        });
        emitter.onError(ex -> remove(subscriber));
        return subscriber;
    }

    public void attachInitialStateAndFlush(
            TrackingSubscriber subscriber,
            Order order,
            TrackingSnapshot snapshot,
            Instant locationAt
    ) {
        TrackedOrderState state = orderStates.compute(order.id(), (id, existing) -> {
            if (existing == null) {
                TrackedOrderState fresh = new TrackedOrderState(order);
                fresh.updateOnlineState(snapshot.rider_online(), locationAt);
                return fresh;
            }
            existing.updateOrder(order);
            if (existing.lastOnline() == null && snapshot.rider_online() != null) {
                existing.updateOnlineState(snapshot.rider_online(), locationAt);
            }
            return existing;
        });

        if (!state.isTerminal() && state.order().assignedRiderId() != null) {
            bindRiderToOrder(state.order().assignedRiderId(), order.id());
        }

        TrackingEventMessage initialMessage = new TrackingEventMessage(
                "snapshot",
                order.id() + "-v" + snapshot.order_version() + "-init",
                snapshot,
                order.status().isTerminal(),
                false
        );

        synchronized (subscriber.queueLock) {
            if (subscriber.closed.get()) {
                return;
            }
            subscriber.initializing = false;
            if (locationAt != null) {
                subscriber.lastLocationAt = locationAt;
            }
            enqueueLocked(subscriber, initialMessage);
            while (!subscriber.initBuffer.isEmpty()) {
                enqueueLocked(subscriber, subscriber.initBuffer.pollFirst());
            }
            scheduleDrainLocked(subscriber);
        }
    }

    public void bindRiderToOrder(UUID riderId, UUID orderId) {
        if (riderId == null || orderId == null) {
            return;
        }
        ordersByRider.computeIfAbsent(riderId, k -> ConcurrentHashMap.newKeySet()).add(orderId);
    }

    public void unbindRiderFromOrder(UUID riderId, UUID orderId) {
        if (riderId == null || orderId == null) {
            return;
        }
        ordersByRider.computeIfPresent(riderId, (k, set) -> {
            set.remove(orderId);
            return set.isEmpty() ? null : set;
        });
    }

    public Set<UUID> getTrackedOrderIdsForRider(UUID riderId) {
        Set<UUID> orders = ordersByRider.get(riderId);
        return (orders == null || orders.isEmpty()) ? Set.of() : Set.copyOf(orders);
    }

    public Optional<TrackedOrderState> getOrderState(UUID orderId) {
        return Optional.ofNullable(orderStates.get(orderId));
    }

    public TrackedOrderState putOrUpdateOrderState(Order order) {
        return orderStates.compute(order.id(), (id, existing) -> {
            if (existing == null) {
                return new TrackedOrderState(order);
            }
            existing.updateOrder(order);
            return existing;
        });
    }

    public boolean hasSubscribers(UUID orderId) {
        CopyOnWriteArrayList<TrackingSubscriber> list = subscribersByOrder.get(orderId);
        return list != null && !list.isEmpty();
    }

    public Collection<UUID> activeOrderIds() {
        return List.copyOf(subscribersByOrder.keySet());
    }

    public List<TrackingSubscriber> allSubscribers() {
        List<TrackingSubscriber> all = new ArrayList<>();
        for (CopyOnWriteArrayList<TrackingSubscriber> list : subscribersByOrder.values()) {
            all.addAll(list);
        }
        return all;
    }

    public int totalSubscriberCount() {
        return totalSubscribers.get();
    }

    public int activeOrderCount() {
        return subscribersByOrder.size();
    }

    public int activeRiderMappingCount() {
        return ordersByRider.size();
    }

    public void publish(UUID orderId, TrackingEventMessage message) {
        CopyOnWriteArrayList<TrackingSubscriber> list = subscribersByOrder.get(orderId);
        if (list == null || list.isEmpty()) {
            if (message.terminal()) {
                cleanupOrderState(orderId);
            }
            return;
        }
        for (TrackingSubscriber sub : list) {
            synchronized (sub.queueLock) {
                if (sub.closed.get()) {
                    continue;
                }
                if (sub.initializing) {
                    if (sub.initBuffer.size() >= MAX_BUFFERED_INIT_EVENTS) {
                        dropSlowSubscriber(sub);
                        continue;
                    }
                    sub.initBuffer.addLast(message);
                } else {
                    enqueueLocked(sub, message);
                    scheduleDrainLocked(sub);
                }
            }
        }
        if (message.terminal()) {
            TrackedOrderState state = orderStates.get(orderId);
            if (state != null && state.order().assignedRiderId() != null) {
                unbindRiderFromOrder(state.order().assignedRiderId(), orderId);
            }
        }
    }

    public void queueHeartbeat(TrackingSubscriber subscriber) {
        synchronized (subscriber.queueLock) {
            if (subscriber.closed.get() || subscriber.initializing || subscriber.terminalQueued) {
                return;
            }
            subscriber.heartbeatPending = true;
            scheduleDrainLocked(subscriber);
        }
    }

    public void closeSubscriber(TrackingSubscriber subscriber) {
        if (remove(subscriber)) {
            safeComplete(subscriber.emitter);
        }
    }

    /**
     * Idempotent removal keyed by subscription identity so double cleanup
     * can never evict a newer subscription for the same order.
     */
    public boolean remove(TrackingSubscriber subscriber) {
        if (!subscriber.closed.compareAndSet(false, true)) {
            return false;
        }
        totalSubscribers.decrementAndGet();

        UUID orderId = subscriber.orderId;
        subscribersByOrder.computeIfPresent(orderId, (id, list) -> {
            list.removeIf(s -> s.subscriptionId.equals(subscriber.subscriptionId));
            return list.isEmpty() ? null : list;
        });

        if (!subscribersByOrder.containsKey(orderId)) {
            cleanupOrderState(orderId);
        }
        return true;
    }

    private void cleanupOrderState(UUID orderId) {
        TrackedOrderState removed = orderStates.remove(orderId);
        if (removed != null && removed.order().assignedRiderId() != null) {
            unbindRiderFromOrder(removed.order().assignedRiderId(), orderId);
        }
    }

    private void enqueueLocked(TrackingSubscriber sub, TrackingEventMessage msg) {
        if (sub.terminalQueued) {
            return;
        }
        TrackingSnapshot snap = msg.payload();
        // Enforce monotonic order_version & location timestamp per subscriber.
        if (snap.order_version() < sub.lastOrderVersion) {
            return;
        }
        if (msg.coalescibleLocation()) {
            Instant locTime = snap.rider_location() == null ? null : snap.rider_location().updated_at();
            if (locTime != null && sub.lastLocationAt != null && locTime.isBefore(sub.lastLocationAt)) {
                return;
            }
            // Coalesce any queued un-sent location update with this fresher one.
            sub.outboundQueue.removeIf(TrackingEventMessage::coalescibleLocation);
            if (locTime != null) {
                sub.lastLocationAt = locTime;
            }
        }
        if (snap.order_version() > sub.lastOrderVersion) {
            sub.lastOrderVersion = snap.order_version();
        }
        if (sub.outboundQueue.size() >= MAX_PENDING_DELIVERY_EVENTS && !msg.terminal()) {
            dropSlowSubscriber(sub);
            return;
        }
        sub.outboundQueue.addLast(msg);
        if (msg.terminal()) {
            sub.terminalQueued = true;
        }
    }

    private void scheduleDrainLocked(TrackingSubscriber sub) {
        if (sub.draining || sub.closed.get()) {
            return;
        }
        sub.draining = true;
        try {
            deliveryExecutor.submit(() -> drainSubscriber(sub));
        } catch (RejectedExecutionException ex) {
            sub.draining = false;
            dropSlowSubscriber(sub);
        }
    }

    private void drainSubscriber(TrackingSubscriber sub) {
        while (true) {
            TrackingEventMessage nextMsg = null;
            boolean sendHeartbeat = false;
            synchronized (sub.queueLock) {
                if (sub.closed.get()) {
                    sub.draining = false;
                    return;
                }
                if (!sub.outboundQueue.isEmpty()) {
                    nextMsg = sub.outboundQueue.pollFirst();
                } else if (sub.heartbeatPending) {
                    sub.heartbeatPending = false;
                    sendHeartbeat = true;
                } else {
                    sub.draining = false;
                    return;
                }
            }

            try {
                if (nextMsg != null) {
                    SseEmitter.SseEventBuilder builder = SseEmitter.event()
                            .name(nextMsg.eventName())
                            .id(nextMsg.eventId())
                            .data(nextMsg.payload(), MediaType.APPLICATION_JSON);
                    sub.emitter.send(builder);
                    if (nextMsg.terminal()) {
                        closeSubscriber(sub);
                        return;
                    }
                } else if (sendHeartbeat) {
                    sub.emitter.send(SseEmitter.event().comment("heartbeat"));
                }
            } catch (IOException | IllegalStateException ex) {
                log.debug("Closing SSE subscriber {} due to write failure: {}", sub.subscriptionId, ex.getClass().getSimpleName());
                closeSubscriber(sub);
                return;
            }
        }
    }

    private void dropSlowSubscriber(TrackingSubscriber sub) {
        log.debug("Dropping slow SSE subscriber {} for order {}", sub.subscriptionId, sub.orderId);
        closeSubscriber(sub);
    }

    private void safeComplete(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (Exception ignored) {
            // Already completed/disconnected.
        }
    }
}
