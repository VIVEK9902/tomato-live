package com.tomato.live.order.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.actor.repository.ActorRepository;
import com.tomato.live.actor.repository.ActorRepository.GeoPoint;
import com.tomato.live.auth.model.AuthenticatedActor;
import com.tomato.live.common.crypto.Hashing;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.common.validation.GeoValidation;
import com.tomato.live.dispatch.event.OrderStatusChangedEvent;
import com.tomato.live.dispatch.repository.AssignmentRepository;
import com.tomato.live.dispatch.repository.DispatchJobRepository;
import com.tomato.live.dispatch.repository.OfferRepository;
import com.tomato.live.order.dto.CreateOrderRequest;
import com.tomato.live.order.dto.OrderPageResponse;
import com.tomato.live.order.dto.OrderResponse;
import com.tomato.live.order.dto.UpdateOrderStatusRequest;
import com.tomato.live.order.model.Order;
import com.tomato.live.order.model.OrderStatus;
import com.tomato.live.order.repository.OrderRepository;
import com.tomato.live.order.repository.OrderRepository.IdempotencyRecord;
import com.tomato.live.rider.model.RiderLocationSnapshot;
import com.tomato.live.rider.service.RiderLocationService;
import com.tomato.live.tracking.model.EtaResult;
import com.tomato.live.tracking.service.EtaService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class OrderService {

    public static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;
    public static final int MAX_PAGE_SIZE = 100;

    private final OrderRepository orderRepository;
    private final ActorRepository actorRepository;
    private final OrderStateMachine orderStateMachine;
    private final OrderAuthorizationService orderAuthorizationService;
    private final DispatchJobRepository dispatchJobRepository;
    private final OfferRepository offerRepository;
    private final AssignmentRepository assignmentRepository;
    private final RiderLocationService riderLocationService;
    private final EtaService etaService;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;

    public OrderService(
            OrderRepository orderRepository,
            ActorRepository actorRepository,
            OrderStateMachine orderStateMachine,
            OrderAuthorizationService orderAuthorizationService,
            DispatchJobRepository dispatchJobRepository,
            OfferRepository offerRepository,
            AssignmentRepository assignmentRepository,
            RiderLocationService riderLocationService,
            EtaService etaService,
            ApplicationEventPublisher eventPublisher,
            ObjectMapper objectMapper
    ) {
        this.orderRepository = orderRepository;
        this.actorRepository = actorRepository;
        this.orderStateMachine = orderStateMachine;
        this.orderAuthorizationService = orderAuthorizationService;
        this.dispatchJobRepository = dispatchJobRepository;
        this.offerRepository = offerRepository;
        this.assignmentRepository = assignmentRepository;
        this.riderLocationService = riderLocationService;
        this.etaService = etaService;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public OrderResponse createOrder(
            AuthenticatedActor customer,
            String rawIdempotencyKey,
            CreateOrderRequest request
    ) {
        if (customer.role() != ActorRole.CUSTOMER) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only CUSTOMER actors can place orders");
        }

        String idempotencyKey = validateIdempotencyKey(rawIdempotencyKey);
        UUID restaurantId = parseUuid(request.restaurant_id(), "VALIDATION_FAILED", "restaurant_id must be a valid UUID");
        BigDecimal normalizedTotal = normalizeAndValidateTotal(request.total());

        String canonicalDelivery = "OMITTED";
        if (request.delivery_location() != null) {
            GeoValidation.requireValidCoordinates(request.delivery_location().lat(), request.delivery_location().lng());
            canonicalDelivery = GeoValidation.toCoordinate(request.delivery_location().lat()).toPlainString()
                    + "," + GeoValidation.toCoordinate(request.delivery_location().lng()).toPlainString();
        }

        // Fingerprint excludes dynamically resolved DB defaults so retries stay stable.
        String canonicalRequest = "v1|restaurant=" + restaurantId
                + "|total=" + normalizedTotal.toPlainString()
                + "|delivery=" + canonicalDelivery;
        String requestHash = Hashing.sha256Hex(canonicalRequest);

        int reserved = orderRepository.reserveIdempotencyKey(customer.id(), idempotencyKey, requestHash);
        if (reserved == 0) {
            return replayOrRejectIdempotency(customer.id(), idempotencyKey, requestHash);
        }

        // Only the winning transaction validates restaurant & creates order/history rows.
        // Any exception rolls back the uncommitted idempotency reservation as well.
        GeoPoint pickup = actorRepository.findActiveRestaurantLocation(restaurantId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "RESTAURANT_NOT_FOUND", "Restaurant not found"));

        GeoPoint delivery;
        if (request.delivery_location() != null) {
            delivery = new GeoPoint(
                    GeoValidation.toCoordinate(request.delivery_location().lat()).doubleValue(),
                    GeoValidation.toCoordinate(request.delivery_location().lng()).doubleValue()
            );
        } else {
            delivery = actorRepository.findCustomerDefaultLocation(customer.id())
                    .orElseThrow(() -> new ApiException(
                            HttpStatus.BAD_REQUEST,
                            "VALIDATION_FAILED",
                            "delivery_location is required when no default customer address exists"
                    ));
        }

        UUID orderId = UUID.randomUUID();
        Order created = orderRepository.insertOrder(
                orderId,
                customer.id(),
                restaurantId,
                normalizedTotal,
                pickup.lat(),
                pickup.lng(),
                delivery.lat(),
                delivery.lng()
        );
        orderRepository.insertStatusHistory(
                created.id(),
                null,
                OrderStatus.PLACED,
                customer.id(),
                "Order placed",
                created.version()
        );

        OrderResponse response = OrderResponse.from(created);
        orderRepository.completeIdempotencyRecord(
                customer.id(),
                idempotencyKey,
                created.id(),
                HttpStatus.CREATED.value(),
                serializeResponse(response)
        );
        return response;
    }

    @Transactional
    public OrderResponse updateStatus(
            AuthenticatedActor actor,
            UUID orderId,
            UpdateOrderStatusRequest request
    ) {
        OrderStatus targetStatus = OrderStatus.fromValue(request.status())
                .orElseThrow(() -> new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "VALIDATION_FAILED",
                        "Unsupported order status: " + request.status()
                ));

        // Strict global lock order: order -> dispatch_job -> rider -> offer -> assignment
        Order locked = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));

        orderStateMachine.validateTransition(locked, targetStatus, actor);

        if (targetStatus == OrderStatus.READY) {
            // Enqueue durable dispatch job inside the SAME transaction as ACCEPTED -> READY.
            // Never calls Redis or rider matching inside the HTTP request.
            Order updated = orderRepository.updateStatus(locked.id(), targetStatus, null);
            orderRepository.insertStatusHistory(
                    updated.id(),
                    locked.status(),
                    targetStatus,
                    actor.id(),
                    "Status changed to " + targetStatus,
                    updated.version()
            );
            dispatchJobRepository.enqueueForOrder(updated.id());
            publishAfterCommit(new OrderStatusChangedEvent(
                    updated.id(), locked.status(), targetStatus, updated.assignedRiderId(), updated.version(), updated.updatedAt()
            ));
            return OrderResponse.from(updated);
        }

        if (targetStatus == OrderStatus.PICKED_UP) {
            if (!assignmentRepository.hasActiveAssignment(locked.id(), actor.id())) {
                throw new ApiException(HttpStatus.CONFLICT, "RIDER_NOT_ASSIGNED", "No active assignment for this rider");
            }
        }

        if (targetStatus == OrderStatus.DELIVERED) {
            dispatchJobRepository.findByOrderIdForUpdate(locked.id());
            offerRepository.lockRiderCapacity(actor.id());
            int released = assignmentRepository.releaseActiveAssignment(locked.id(), "DELIVERED");
            if (released != 1) {
                throw new ApiException(HttpStatus.CONFLICT, "INVALID_TRANSITION", "No active assignment to release");
            }
        }

        if (targetStatus == OrderStatus.CANCELLED) {
            dispatchJobRepository.findByOrderIdForUpdate(locked.id());
            if (locked.assignedRiderId() != null) {
                offerRepository.lockRiderCapacity(locked.assignedRiderId());
            }
            offerRepository.cancelPendingOffersForOrder(locked.id());
            dispatchJobRepository.cancelJob(locked.id());
            assignmentRepository.releaseActiveAssignment(locked.id(), "CANCELLED");
        }

        String reason = (request.reason() == null || request.reason().isBlank())
                ? null
                : request.reason().trim();

        Order updated = orderRepository.updateStatus(
                locked.id(),
                targetStatus,
                targetStatus == OrderStatus.CANCELLED ? reason : null
        );
        orderRepository.insertStatusHistory(
                updated.id(),
                locked.status(),
                targetStatus,
                actor.id(),
                reason != null ? reason : "Status changed to " + targetStatus,
                updated.version()
        );

        publishAfterCommit(new OrderStatusChangedEvent(
                updated.id(), locked.status(), targetStatus, updated.assignedRiderId(), updated.version(), updated.updatedAt()
        ));
        return OrderResponse.from(updated);
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrder(AuthenticatedActor actor, UUID orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));
        if (!orderAuthorizationService.canRead(order, actor)) {
            // Return 404 to avoid leaking existence of other actors' orders.
            throw new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found");
        }
        EtaResult eta = computeEtaSafely(order);
        return OrderResponse.fromWithEta(order, eta);
    }

    private EtaResult computeEtaSafely(Order order) {
        if (order.assignedRiderId() == null || order.status().isTerminal()) {
            return etaService.estimate(order, null, Instant.now(), false);
        }
        try {
            Optional<RiderLocationSnapshot> loc = riderLocationService.getLatestRiderLocation(order.assignedRiderId());
            return etaService.estimate(order, loc.orElse(null), Instant.now(), false);
        } catch (ApiException ex) {
            return etaService.estimate(order, null, Instant.now(), true);
        }
    }

    @Transactional(readOnly = true)
    public OrderPageResponse listOrders(
            AuthenticatedActor actor,
            int page,
            int size,
            String statusParam
    ) {
        if (page < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "page must be non-negative");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_FAILED",
                    "size must be between 1 and " + MAX_PAGE_SIZE
            );
        }
        OrderStatus statusFilter = null;
        if (statusParam != null && !statusParam.isBlank()) {
            statusFilter = OrderStatus.fromValue(statusParam.trim())
                    .orElseThrow(() -> new ApiException(
                            HttpStatus.BAD_REQUEST,
                            "VALIDATION_FAILED",
                            "Unsupported status filter: " + statusParam
                    ));
        }

        long offset = (long) page * size;
        if (offset > Integer.MAX_VALUE) {
            return new OrderPageResponse(List.of(), page, size, 0L, 0);
        }

        long totalElements = orderRepository.countScoped(actor.role(), actor.id(), statusFilter);
        List<OrderResponse> orders = orderRepository
                .findPage(actor.role(), actor.id(), statusFilter, size, (int) offset)
                .stream()
                .map(OrderResponse::from)
                .toList();
        int totalPages = totalElements == 0 ? 0 : (int) Math.ceil((double) totalElements / size);
        return new OrderPageResponse(orders, page, size, totalElements, totalPages);
    }

    private OrderResponse replayOrRejectIdempotency(UUID customerId, String key, String requestHash) {
        IdempotencyRecord existing = orderRepository.findIdempotencyRecord(customerId, key)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.CONFLICT,
                        "IDEMPOTENCY_CONFLICT",
                        "Concurrent request conflict; please retry"
                ));

        if (!existing.requestHash().equals(requestHash)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "IDEMPOTENCY_KEY_REUSED",
                    "Idempotency-Key was already used with a different request payload"
            );
        }
        if (existing.responseBodyJson() == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "IDEMPOTENCY_CONFLICT",
                    "Idempotent request is still in progress; please retry"
            );
        }
        try {
            return objectMapper.readValue(existing.responseBodyJson(), OrderResponse.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to deserialize persisted idempotency response", ex);
        }
    }

    private String validateIdempotencyKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_FAILED",
                    "Idempotency-Key header must not be blank"
            );
        }
        String trimmed = rawKey.trim();
        if (trimmed.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_FAILED",
                    "Idempotency-Key header must be at most " + MAX_IDEMPOTENCY_KEY_LENGTH + " characters"
            );
        }
        return trimmed;
    }

    private BigDecimal normalizeAndValidateTotal(BigDecimal rawTotal) {
        if (rawTotal == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "total is required");
        }
        if (rawTotal.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "total must be positive");
        }
        BigDecimal stripped = rawTotal.stripTrailingZeros();
        if (stripped.scale() > 2) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_FAILED",
                    "total must have at most 2 decimal places"
            );
        }
        BigDecimal normalized = rawTotal.setScale(2, RoundingMode.UNNECESSARY);
        // Matches NUMERIC(14, 2) upper bound
        if (normalized.precision() > 14) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_FAILED",
                    "total exceeds maximum supported amount"
            );
        }
        return normalized;
    }

    private UUID parseUuid(String value, String errorCode, String message) {
        try {
            return UUID.fromString(value.trim());
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, errorCode, message);
        }
    }

    private String serializeResponse(OrderResponse response) {
        try {
            return objectMapper.writeValueAsString(response);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize idempotency response", ex);
        }
    }

    private void publishAfterCommit(OrderStatusChangedEvent event) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    eventPublisher.publishEvent(event);
                }
            });
        } else {
            eventPublisher.publishEvent(event);
        }
    }
}
