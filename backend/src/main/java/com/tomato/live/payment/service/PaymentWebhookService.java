package com.tomato.live.payment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.common.crypto.Hashing;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.order.model.Order;
import com.tomato.live.order.model.OrderStatus;
import com.tomato.live.order.repository.OrderRepository;
import com.tomato.live.payment.dto.PaymentWebhookRequest;
import com.tomato.live.payment.dto.PaymentWebhookResponse;
import com.tomato.live.payment.repository.PaymentRepository;
import com.tomato.live.payment.security.WebhookSignatureVerifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;
import java.util.UUID;

@Service
public class PaymentWebhookService {

    private static final String SUPPORTED_EVENT_TYPE = "payment.succeeded";
    private static final int MAX_EVENT_ID_LENGTH = 128;

    private final WebhookSignatureVerifier signatureVerifier;
    private final ObjectMapper objectMapper;
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;

    public PaymentWebhookService(
            WebhookSignatureVerifier signatureVerifier,
            ObjectMapper objectMapper,
            OrderRepository orderRepository,
            PaymentRepository paymentRepository
    ) {
        this.signatureVerifier = signatureVerifier;
        this.objectMapper = objectMapper;
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
    }

    @Transactional
    public PaymentWebhookResponse processWebhook(String signatureHeader, byte[] rawBody) {
        // 1. Verify HMAC-SHA256 strictly against unchanged raw bytes BEFORE parsing JSON.
        signatureVerifier.verify(signatureHeader, rawBody);

        // 2. Parse and validate event payload.
        PaymentWebhookRequest event = parsePayload(rawBody);
        ValidatedPayment validated = validateEvent(event);
        String payloadHash = Hashing.sha256Hex(rawBody);

        // 3. Check if this provider event ID was already recorded (covers cross-order & fresh-ts replay).
        if (paymentRepository.existsByProviderEventId(validated.eventId())) {
            throw new ApiException(HttpStatus.CONFLICT, "PAYMENT_REPLAY", "Payment event already processed");
        }

        // 4. Lock target order row (canonical lock order starts with order).
        Optional<Order> orderOpt = orderRepository.findByIdForUpdate(validated.orderId());
        if (orderOpt.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found");
        }
        Order order = orderOpt.get();

        // Re-check replay after acquiring the order lock to serialize concurrent identical events.
        if (paymentRepository.existsByProviderEventId(validated.eventId())) {
            throw new ApiException(HttpStatus.CONFLICT, "PAYMENT_REPLAY", "Payment event already processed");
        }

        if (order.isPaid()) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_PAID", "Order is already paid");
        }

        if (order.status() == OrderStatus.CANCELLED) {
            throw new ApiException(HttpStatus.CONFLICT, "ORDER_CANCELLED", "Cannot apply payment to a cancelled order");
        }

        BigDecimal orderTotal = order.total().setScale(2, RoundingMode.UNNECESSARY);
        if (validated.amount().compareTo(orderTotal) != 0) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "AMOUNT_MISMATCH",
                    "Payment amount does not match order total"
            );
        }

        // 5. Atomically insert unique payment event (guards concurrent cross-order event ID reuse).
        int inserted = paymentRepository.insertPaymentEventIfAbsent(
                UUID.randomUUID(),
                validated.eventId(),
                order.id(),
                validated.amount(),
                payloadHash
        );
        if (inserted == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "PAYMENT_REPLAY", "Payment event already processed");
        }

        // 6. Set orders.paid_at while leaving order lifecycle status as PLACED.
        int updated = paymentRepository.markOrderPaid(order.id());
        if (updated != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_PAID", "Order payment state already finalized");
        }

        return new PaymentWebhookResponse(true, order.id().toString(), "PAID");
    }

    private PaymentWebhookRequest parsePayload(byte[] rawBody) {
        if (rawBody.length == 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_JSON", "Malformed or missing JSON request body");
        }
        try {
            return objectMapper.readValue(rawBody, PaymentWebhookRequest.class);
        } catch (IOException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_JSON", "Malformed or missing JSON request body");
        }
    }

    private ValidatedPayment validateEvent(PaymentWebhookRequest event) {
        if (event == null || event.id() == null || event.id().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "event id is required");
        }
        String eventId = event.id().trim();
        if (eventId.length() > MAX_EVENT_ID_LENGTH) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_FAILED",
                    "event id must be at most " + MAX_EVENT_ID_LENGTH + " characters"
            );
        }
        if (!SUPPORTED_EVENT_TYPE.equals(event.type())) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "UNSUPPORTED_EVENT_TYPE",
                    "Unsupported payment event type"
            );
        }
        if (event.data() == null || event.data().order_id() == null || event.data().order_id().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "data.order_id is required");
        }
        UUID orderId;
        try {
            orderId = UUID.fromString(event.data().order_id().trim());
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "data.order_id must be a valid UUID");
        }
        BigDecimal rawAmount = event.data().amount();
        if (rawAmount == null || rawAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "data.amount must be positive");
        }
        if (rawAmount.stripTrailingZeros().scale() > 2) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_FAILED",
                    "data.amount must have at most 2 decimal places"
            );
        }
        BigDecimal normalizedAmount = rawAmount.setScale(2, RoundingMode.UNNECESSARY);
        if (normalizedAmount.precision() > 14) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_FAILED",
                    "data.amount exceeds maximum supported amount"
            );
        }
        return new ValidatedPayment(eventId, orderId, normalizedAmount);
    }

    private record ValidatedPayment(String eventId, UUID orderId, BigDecimal amount) {
    }
}
