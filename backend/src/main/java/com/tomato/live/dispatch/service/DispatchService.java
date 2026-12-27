package com.tomato.live.dispatch.service;

import com.tomato.live.common.error.ApiException;
import com.tomato.live.dispatch.config.DispatchProperties;
import com.tomato.live.dispatch.model.DispatchJob;
import com.tomato.live.dispatch.model.DispatchJobStatus;
import com.tomato.live.dispatch.model.RiderOffer;
import com.tomato.live.dispatch.repository.DispatchJobRepository;
import com.tomato.live.dispatch.repository.OfferRepository;
import com.tomato.live.dispatch.repository.OfferRepository.RiderCapacitySnapshot;
import com.tomato.live.order.model.Order;
import com.tomato.live.order.model.OrderStatus;
import com.tomato.live.order.repository.OrderRepository;
import com.tomato.live.rider.model.NearbyRider;
import com.tomato.live.rider.model.RiderLocationSnapshot;
import com.tomato.live.rider.service.RiderLocationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Durable PostgreSQL-backed dispatch processor.
 * Uses explicit TransactionTemplate boundaries (READ_COMMITTED) so external Redis GEO
 * lookups never hold database locks.
 *
 * Global lock order for multi-row business transactions:
 *   order -> dispatch_job -> rider_profile -> rider_offer -> rider_assignment
 */
@Service
public class DispatchService {

    private static final Logger log = LoggerFactory.getLogger(DispatchService.class);
    private static final int INITIAL_SEARCH_LIMIT = 32;
    private static final int MAX_SEARCH_LIMIT = 1000;

    private enum PrepareOutcome {
        PROCEED,
        DONE
    }

    private enum ReserveOutcome {
        RESERVED,
        CANDIDATE_UNAVAILABLE,
        DONE
    }

    private record PrepareResult(
            PrepareOutcome outcome,
            Order order,
            int dispatchRound,
            int attemptCount
    ) {
    }

    private final DispatchProperties properties;
    private final DispatchJobRepository jobRepository;
    private final OfferRepository offerRepository;
    private final OrderRepository orderRepository;
    private final RiderLocationService riderLocationService;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate tx;

    public DispatchService(
            DispatchProperties properties,
            DispatchJobRepository jobRepository,
            OfferRepository offerRepository,
            OrderRepository orderRepository,
            RiderLocationService riderLocationService,
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager txManager
    ) {
        this.properties = properties;
        this.jobRepository = jobRepository;
        this.offerRepository = offerRepository;
        this.orderRepository = orderRepository;
        this.riderLocationService = riderLocationService;
        this.jdbcTemplate = jdbcTemplate;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public List<DispatchJob> claimDueJobs(int batchSize) {
        return tx.execute(status -> jobRepository.claimDueJobs(batchSize, properties.leaseSeconds()));
    }

    public void processClaimedJob(DispatchJob claimed) {
        UUID orderId = claimed.orderId();
        UUID claimToken = claimed.claimToken();
        try {
            // 1. Validate claim, order state, and expire any past-deadline pending offer.
            PrepareResult prep = tx.execute(status -> prepareJob(orderId, claimToken));
            if (prep == null || prep.outcome() == PrepareOutcome.DONE) {
                return;
            }

            Order order = prep.order();
            int round = prep.dispatchRound();

            // 2. External Redis GEO lookup + batched SQL availability filter OUTSIDE DB claim locks.
            Set<UUID> attemptedInRound = offerRepository.findAttemptedRidersInRound(orderId, round);
            List<NearbyRider> candidates;
            try {
                candidates = findEligibleCandidates(order, attemptedInRound);
            } catch (ApiException ex) {
                if ("LOCATION_STORE_UNAVAILABLE".equals(ex.getCode())) {
                    scheduleRetry(orderId, claimToken, computeBackoffMs(prep.attemptCount()), round, "LOCATION_STORE_UNAVAILABLE");
                    return;
                }
                throw ex;
            }

            // 3. Try reserving nearest eligible candidates one at a time under rider row lock.
            for (NearbyRider candidate : candidates) {
                if (!isStillFresh(candidate.riderId())) {
                    continue;
                }
                ReserveOutcome reserveOutcome;
                try {
                    reserveOutcome = tx.execute(status ->
                            tryReserveCandidate(orderId, claimToken, round, candidate)
                    );
                } catch (DataIntegrityViolationException ex) {
                    // Partial unique index safety net: another worker or path already created a pending offer.
                    return;
                } catch (PessimisticLockingFailureException ex) {
                    continue;
                }

                if (reserveOutcome == ReserveOutcome.RESERVED || reserveOutcome == ReserveOutcome.DONE) {
                    return;
                }
            }

            // 4. No eligible candidate reserved in this cycle.
            if (!attemptedInRound.isEmpty() && hasAnyOnlineAvailableIgnoringAttemptHistory(order)) {
                long cooldown = addJitter(properties.roundCooldownMs());
                scheduleRetry(orderId, claimToken, cooldown, round + 1, "ROUND_EXHAUSTED");
            } else {
                long backoff = computeBackoffMs(prep.attemptCount());
                scheduleRetry(orderId, claimToken, backoff, round, "NO_ELIGIBLE_RIDER");
            }
        } catch (PessimisticLockingFailureException ex) {
            log.debug("Transient lock contention dispatching order {}: {}", orderId, ex.getClass().getSimpleName());
        } catch (Exception ex) {
            log.warn("Unexpected dispatch error for order {}: {}", orderId, ex.getClass().getSimpleName());
            try {
                scheduleRetry(orderId, claimToken, computeBackoffMs(claimed.attemptCount()), claimed.dispatchRound(), "DISPATCH_ERROR");
            } catch (Exception ignored) {
                // Lease expiry will reclaim if DB connection was temporarily lost.
            }
        }
    }

    private PrepareResult prepareJob(UUID orderId, UUID claimToken) {
        // Strict lock order: order -> dispatch_job -> offer
        Optional<Order> orderOpt = orderRepository.findByIdForUpdate(orderId);
        Optional<DispatchJob> jobOpt = jobRepository.findByOrderIdForUpdate(orderId);
        if (jobOpt.isEmpty()) {
            return new PrepareResult(PrepareOutcome.DONE, null, 1, 0);
        }
        DispatchJob job = jobOpt.get();
        if (!isValidClaim(job, claimToken)) {
            return new PrepareResult(PrepareOutcome.DONE, null, job.dispatchRound(), job.attemptCount());
        }

        if (orderOpt.isEmpty()) {
            jobRepository.cancelJob(orderId);
            return new PrepareResult(PrepareOutcome.DONE, null, job.dispatchRound(), job.attemptCount());
        }
        Order order = orderOpt.get();
        if (order.status() == OrderStatus.CANCELLED) {
            offerRepository.cancelPendingOffersForOrder(orderId);
            jobRepository.cancelJob(orderId);
            return new PrepareResult(PrepareOutcome.DONE, order, job.dispatchRound(), job.attemptCount());
        }
        if (order.status() != OrderStatus.READY || order.assignedRiderId() != null) {
            jobRepository.completeJobIfClaimed(orderId, claimToken);
            return new PrepareResult(PrepareOutcome.DONE, order, job.dispatchRound(), job.attemptCount());
        }

        Optional<RiderOffer> pendingOpt = offerRepository.findPendingOfferForOrderForUpdate(orderId);
        if (pendingOpt.isPresent()) {
            RiderOffer pending = pendingOpt.get();
            int expired = offerRepository.expirePendingOfferIfPastDeadline(pending.id());
            if (expired == 0) {
                // Offer is still unexpired; re-park job until expiry conditional on claim token.
                jobRepository.markWaitingOffer(orderId, claimToken, pending.expiresAt());
                return new PrepareResult(PrepareOutcome.DONE, order, job.dispatchRound(), job.attemptCount());
            }
        }

        return new PrepareResult(PrepareOutcome.PROCEED, order, job.dispatchRound(), job.attemptCount());
    }

    private ReserveOutcome tryReserveCandidate(
            UUID orderId,
            UUID claimToken,
            int dispatchRound,
            NearbyRider candidate
    ) {
        // Strict lock order: order -> dispatch_job -> rider_profile -> offer
        Optional<Order> orderOpt = orderRepository.findByIdForUpdate(orderId);
        Optional<DispatchJob> jobOpt = jobRepository.findByOrderIdForUpdate(orderId);
        if (jobOpt.isEmpty() || !isValidClaim(jobOpt.get(), claimToken)) {
            return ReserveOutcome.DONE;
        }
        if (orderOpt.isEmpty()) {
            jobRepository.cancelJob(orderId);
            return ReserveOutcome.DONE;
        }
        Order order = orderOpt.get();
        if (order.status() == OrderStatus.CANCELLED) {
            offerRepository.cancelPendingOffersForOrder(orderId);
            jobRepository.cancelJob(orderId);
            return ReserveOutcome.DONE;
        }
        if (order.status() != OrderStatus.READY || order.assignedRiderId() != null) {
            jobRepository.completeJobIfClaimed(orderId, claimToken);
            return ReserveOutcome.DONE;
        }

        // Lock single candidate rider row before authoritative capacity calculation.
        Optional<Integer> capacityOpt = offerRepository.lockRiderCapacity(candidate.riderId());
        if (capacityOpt.isEmpty()) {
            return ReserveOutcome.CANDIDATE_UNAVAILABLE;
        }
        int capacity = capacityOpt.get();

        // Check no pending offer appeared concurrently for this order.
        Optional<RiderOffer> existingPending = offerRepository.findPendingOfferForOrderForUpdate(orderId);
        if (existingPending.isPresent()) {
            jobRepository.markWaitingOffer(orderId, claimToken, existingPending.get().expiresAt());
            return ReserveOutcome.DONE;
        }

        // Fresh canonical load count inside the rider row lock.
        int currentLoad = offerRepository.calculateRiderLoad(candidate.riderId(), null);
        if (currentLoad >= capacity) {
            return ReserveOutcome.CANDIDATE_UNAVAILABLE;
        }

        RiderOffer offer = offerRepository.createPendingOffer(
                orderId,
                candidate.riderId(),
                dispatchRound,
                properties.offerTtlSeconds(),
                candidate.distanceMeters()
        );
        int parked = jobRepository.markWaitingOffer(orderId, claimToken, offer.expiresAt());
        if (parked != 1) {
            throw new IllegalStateException("Claim lost while parking offer for order " + orderId);
        }
        return ReserveOutcome.RESERVED;
    }

    private List<NearbyRider> findEligibleCandidates(Order order, Set<UUID> attemptedInRound) {
        int searchLimit = INITIAL_SEARCH_LIMIT;
        while (true) {
            List<NearbyRider> nearby = riderLocationService.findNearbyOnlineRiders(
                    order.pickupLatitude(),
                    order.pickupLongitude(),
                    properties.searchRadiusKm(),
                    searchLimit
            );
            if (nearby.isEmpty()) {
                return List.of();
            }

            List<UUID> ids = nearby.stream().map(NearbyRider::riderId).toList();
            Map<UUID, RiderCapacitySnapshot> capacities = offerRepository.findRiderCapacitiesBatch(ids);

            List<NearbyRider> eligible = new ArrayList<>();
            for (NearbyRider rider : nearby) {
                if (attemptedInRound.contains(rider.riderId())) {
                    continue;
                }
                RiderCapacitySnapshot snap = capacities.get(rider.riderId());
                if (snap != null && snap.hasAvailableSlot()) {
                    eligible.add(rider);
                }
            }

            if (!eligible.isEmpty() || nearby.size() < searchLimit || searchLimit >= MAX_SEARCH_LIMIT) {
                if (eligible.isEmpty() && nearby.size() >= MAX_SEARCH_LIMIT) {
                    log.warn("Candidate search hit hard cap of {} riders for order {}", MAX_SEARCH_LIMIT, order.id());
                }
                return eligible;
            }
            searchLimit = Math.min(searchLimit * 2, MAX_SEARCH_LIMIT);
        }
    }

    private boolean hasAnyOnlineAvailableIgnoringAttemptHistory(Order order) {
        List<NearbyRider> nearby = riderLocationService.findNearbyOnlineRiders(
                order.pickupLatitude(),
                order.pickupLongitude(),
                properties.searchRadiusKm(),
                INITIAL_SEARCH_LIMIT
        );
        if (nearby.isEmpty()) {
            return false;
        }
        Map<UUID, RiderCapacitySnapshot> capacities = offerRepository.findRiderCapacitiesBatch(
                nearby.stream().map(NearbyRider::riderId).toList()
        );
        return capacities.values().stream().anyMatch(RiderCapacitySnapshot::hasAvailableSlot);
    }

    private boolean isStillFresh(UUID riderId) {
        try {
            Optional<RiderLocationSnapshot> snap = riderLocationService.getLatestRiderLocation(riderId);
            return snap.isPresent() && snap.get().online();
        } catch (ApiException ex) {
            return false;
        }
    }

    private void scheduleRetry(UUID orderId, UUID claimToken, long delayMillis, int nextRound, String errorCode) {
        tx.executeWithoutResult(status ->
                jobRepository.scheduleRetry(orderId, claimToken, delayMillis, nextRound, errorCode)
        );
    }

    private boolean isValidClaim(DispatchJob job, UUID claimToken) {
        if (job.status() != DispatchJobStatus.PROCESSING
                || job.claimToken() == null
                || !job.claimToken().equals(claimToken)
                || job.leaseUntil() == null) {
            return false;
        }
        Boolean valid = jdbcTemplate.queryForObject(
                "SELECT (lease_until > clock_timestamp()) FROM dispatch_jobs WHERE order_id = ?",
                Boolean.class,
                job.orderId()
        );
        return Boolean.TRUE.equals(valid);
    }

    private long computeBackoffMs(int attemptCount) {
        long min = Math.max(100L, properties.noRiderBackoffMinMs());
        long max = Math.max(min, properties.noRiderBackoffMaxMs());
        int shift = Math.min(Math.max(0, attemptCount - 1), 6);
        long base = Math.min(max, min * (1L << shift));
        return addJitter(base);
    }

    private long addJitter(long baseMs) {
        long jitter = Math.max(1L, baseMs / 5L);
        return baseMs + ThreadLocalRandom.current().nextLong(0L, jitter);
    }
}
