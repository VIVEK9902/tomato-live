package com.tomato.live.support.service;

import com.tomato.live.common.error.ApiException;
import com.tomato.live.order.model.Order;
import com.tomato.live.order.repository.OrderRepository;
import com.tomato.live.rider.model.RiderLocationSnapshot;
import com.tomato.live.rider.service.RiderLocationService;
import com.tomato.live.support.model.DelayAssessment;
import com.tomato.live.support.model.OrderDelayEvidence;
import com.tomato.live.support.repository.OrderDelayEvidenceRepository;
import com.tomato.live.tracking.model.EtaResult;
import com.tomato.live.tracking.service.EtaService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Loads one coherent, read-only, authoritative order + dispatch evidence + Redis presence + ETA snapshot.
 * Never holds database locks or transactions across external AI provider calls.
 */
@Service
public class OrderSupportSnapshotService {

    public record SupportSnapshot(
            Order order,
            OrderDelayEvidence evidence,
            RiderLocationSnapshot riderLocation,
            boolean storeUnavailable,
            EtaResult eta,
            DelayAssessment delay,
            Instant assessedAt
    ) {
    }

    private final OrderRepository orderRepository;
    private final OrderDelayEvidenceRepository evidenceRepository;
    private final RiderLocationService riderLocationService;
    private final EtaService etaService;
    private final DelayClassificationService delayService;
    private final Clock clock;

    public OrderSupportSnapshotService(
            OrderRepository orderRepository,
            OrderDelayEvidenceRepository evidenceRepository,
            RiderLocationService riderLocationService,
            EtaService etaService,
            DelayClassificationService delayService,
            Clock clock
    ) {
        this.orderRepository = orderRepository;
        this.evidenceRepository = evidenceRepository;
        this.riderLocationService = riderLocationService;
        this.etaService = etaService;
        this.delayService = delayService;
        this.clock = clock;
    }

    public SupportSnapshot capture(UUID orderId) {
        Instant now = clock.instant();
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));
        OrderDelayEvidence evidence = evidenceRepository.findEvidenceForOrder(orderId);

        boolean storeUnavailable = false;
        RiderLocationSnapshot riderLocation = null;
        if (!order.status().isTerminal() && order.assignedRiderId() != null) {
            try {
                riderLocation = riderLocationService.getLatestRiderLocation(order.assignedRiderId()).orElse(null);
            } catch (ApiException ex) {
                storeUnavailable = true;
            }
        }

        EtaResult eta = etaService.estimate(order, riderLocation, now, storeUnavailable);
        DelayAssessment delay = delayService.classify(order, evidence, riderLocation, storeUnavailable, now);
        return new SupportSnapshot(order, evidence, riderLocation, storeUnavailable, eta, delay, now);
    }
}
