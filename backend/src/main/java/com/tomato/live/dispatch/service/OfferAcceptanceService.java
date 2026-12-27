package com.tomato.live.dispatch.service;

import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.auth.model.AuthenticatedActor;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.dispatch.dto.AcceptOfferResponse;
import com.tomato.live.dispatch.event.OrderAssignedEvent;
import com.tomato.live.dispatch.model.OfferStatus;
import com.tomato.live.dispatch.model.RiderOffer;
import com.tomato.live.dispatch.repository.AssignmentRepository;
import com.tomato.live.dispatch.repository.DispatchJobRepository;
import com.tomato.live.dispatch.repository.OfferRepository;
import com.tomato.live.order.model.Order;
import com.tomato.live.order.model.OrderStatus;
import com.tomato.live.order.repository.OrderRepository;
import com.tomato.live.rider.model.RiderLocationSnapshot;
import com.tomato.live.rider.service.RiderLocationService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;
import java.util.UUID;

/**
 * Atomic, deadlock-safe offer acceptance and reservation-to-assignment conversion.
 *
 * Uses TransactionTemplate returning a typed outcome so that when late acceptance
 * detects an expired offer before the worker sweeps it, the expiry + job expedite
 * COMMIT cleanly BEFORE throwing HTTP 409 OFFER_EXPIRED.
 *
 * Global lock order: order -> dispatch_job -> rider_profile -> rider_offer -> rider_assignment
 */
@Service
public class OfferAcceptanceService {

    private sealed interface Outcome {
        record Accepted(AcceptOfferResponse response, OrderAssignedEvent event) implements Outcome {
        }

        record Rejected(HttpStatus status, String code, String message) implements Outcome {
        }
    }

    private final OrderRepository orderRepository;
    private final DispatchJobRepository jobRepository;
    private final OfferRepository offerRepository;
    private final AssignmentRepository assignmentRepository;
    private final RiderLocationService riderLocationService;
    private final JdbcTemplate jdbcTemplate;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate tx;

    public OfferAcceptanceService(
            OrderRepository orderRepository,
            DispatchJobRepository jobRepository,
            OfferRepository offerRepository,
            AssignmentRepository assignmentRepository,
            RiderLocationService riderLocationService,
            JdbcTemplate jdbcTemplate,
            ApplicationEventPublisher eventPublisher,
            PlatformTransactionManager txManager
    ) {
        this.orderRepository = orderRepository;
        this.jobRepository = jobRepository;
        this.offerRepository = offerRepository;
        this.assignmentRepository = assignmentRepository;
        this.riderLocationService = riderLocationService;
        this.jdbcTemplate = jdbcTemplate;
        this.eventPublisher = eventPublisher;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public AcceptOfferResponse acceptOffer(AuthenticatedActor actor, UUID pathRiderId, UUID offerId) {
        if (actor.role() != ActorRole.RIDER || !actor.id().equals(pathRiderId)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "RIDER_ACCESS_DENIED",
                    "Only the rider can accept their own offers"
            );
        }

        // Non-locking initial lookup solely to identify the order and enforce offer ownership early.
        RiderOffer initial = offerRepository.findById(offerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "OFFER_NOT_FOUND", "Offer not found"));
        if (!initial.riderId().equals(pathRiderId)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "RIDER_ACCESS_DENIED",
                    "Only the rider can accept their own offers"
            );
        }

        // Bounded Redis freshness read outside database locks (re-checked before decision).
        Optional<RiderLocationSnapshot> locationSnapshot = riderLocationService.getLatestRiderLocation(pathRiderId);

        Outcome outcome = tx.execute(status -> executeAcceptLocked(initial.orderId(), pathRiderId, offerId, locationSnapshot));
        if (outcome instanceof Outcome.Accepted accepted) {
            // Published strictly AFTER commit (never fires on rolled-back transactions).
            eventPublisher.publishEvent(accepted.event());
            return accepted.response();
        }
        if (outcome instanceof Outcome.Rejected rejected) {
            throw new ApiException(rejected.status(), rejected.code(), rejected.message());
        }
        throw new IllegalStateException("Unexpected offer acceptance outcome");
    }

    private Outcome executeAcceptLocked(
            UUID orderId,
            UUID riderId,
            UUID offerId,
            Optional<RiderLocationSnapshot> locationSnapshot
    ) {
        // Strict global lock order: order -> dispatch_job -> rider_profile -> rider_offer
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElse(null);
        jobRepository.findByOrderIdForUpdate(orderId);
        Optional<Integer> capacityOpt = offerRepository.lockRiderCapacity(riderId);
        RiderOffer offer = offerRepository.findByIdForUpdate(offerId)
                .orElse(null);

        if (offer == null) {
            return new Outcome.Rejected(HttpStatus.NOT_FOUND, "OFFER_NOT_FOUND", "Offer not found");
        }
        if (!offer.riderId().equals(riderId)) {
            return new Outcome.Rejected(
                    HttpStatus.FORBIDDEN,
                    "RIDER_ACCESS_DENIED",
                    "Only the rider can accept their own offers"
            );
        }
        if (offer.status() == OfferStatus.ACCEPTED) {
            return new Outcome.Rejected(HttpStatus.CONFLICT, "OFFER_ALREADY_ACCEPTED", "Offer was already accepted");
        }
        if (offer.status() == OfferStatus.EXPIRED) {
            return new Outcome.Rejected(HttpStatus.CONFLICT, "OFFER_EXPIRED", "Offer has expired");
        }
        if (offer.status() != OfferStatus.PENDING) {
            return new Outcome.Rejected(HttpStatus.CONFLICT, "OFFER_NOT_PENDING", "Offer is no longer pending");
        }
        if (order == null || order.status() != OrderStatus.READY) {
            return new Outcome.Rejected(HttpStatus.CONFLICT, "INVALID_ORDER_STATE", "Order is not READY for assignment");
        }
        if (order.assignedRiderId() != null) {
            return new Outcome.Rejected(HttpStatus.CONFLICT, "ORDER_ALREADY_ASSIGNED", "Order is already assigned");
        }
        if (capacityOpt.isEmpty()) {
            return new Outcome.Rejected(HttpStatus.FORBIDDEN, "RIDER_ACCESS_DENIED", "Rider account is disabled");
        }

        // Check PostgreSQL wall-clock expiry FIRST so expired offers commit recovery state cleanly.
        Boolean isExpiredNow = jdbcTemplate.queryForObject(
                "SELECT (expires_at <= clock_timestamp()) FROM rider_offers WHERE id = ?",
                Boolean.class,
                offerId
        );
        if (Boolean.TRUE.equals(isExpiredNow)) {
            offerRepository.expireOfferById(offerId);
            jobRepository.expediteAfterExpiredOffer(orderId);
            // Return Rejected (do NOT throw!) so expiry + expedite COMMIT before returning HTTP 409.
            return new Outcome.Rejected(HttpStatus.CONFLICT, "OFFER_EXPIRED", "Offer has expired");
        }

        if (locationSnapshot.isEmpty() || !locationSnapshot.get().online()) {
            return new Outcome.Rejected(HttpStatus.CONFLICT, "RIDER_OFFLINE", "Rider must be online to accept an offer");
        }

        // Canonical reservation-to-assignment conversion: exclude THIS offer from other pending slots.
        int capacity = capacityOpt.get();
        int otherLoad = offerRepository.calculateRiderLoad(riderId, offerId);
        if (otherLoad + 1 > capacity) {
            return new Outcome.Rejected(
                    HttpStatus.CONFLICT,
                    "RIDER_CAPACITY_EXCEEDED",
                    "Accepting this offer would exceed rider capacity"
            );
        }

        // Final conditional write evaluated with PostgreSQL clock_timestamp() AFTER all lock waits.
        Optional<RiderOffer> acceptedOpt = offerRepository.acceptPendingOfferAtomically(offerId, riderId);
        if (acceptedOpt.isEmpty()) {
            // Lost the deadline race right between the SELECT and UPDATE.
            int expired = offerRepository.expirePendingOfferIfPastDeadline(offerId);
            if (expired > 0) {
                jobRepository.expediteAfterExpiredOffer(orderId);
                return new Outcome.Rejected(HttpStatus.CONFLICT, "OFFER_EXPIRED", "Offer has expired");
            }
            return new Outcome.Rejected(HttpStatus.CONFLICT, "OFFER_NOT_PENDING", "Offer is no longer pending");
        }
        RiderOffer acceptedOffer = acceptedOpt.get();

        // Any failure below rolls back the entire assignment transaction (including offer ACCEPTED).
        assignmentRepository.insertAssignment(orderId, riderId, offerId);
        int assignedRows = orderRepository.assignRiderAtomically(orderId, riderId);
        if (assignedRows != 1) {
            throw new IllegalStateException("Order assignment conditional update failed for order " + orderId);
        }
        jobRepository.completeJob(orderId);

        AcceptOfferResponse response = new AcceptOfferResponse(
                offerId.toString(),
                orderId.toString(),
                riderId.toString(),
                OfferStatus.ACCEPTED.name(),
                OrderStatus.READY.name()
        );
        OrderAssignedEvent event = new OrderAssignedEvent(orderId, riderId, offerId, acceptedOffer.acceptedAt());
        return new Outcome.Accepted(response, event);
    }
}
