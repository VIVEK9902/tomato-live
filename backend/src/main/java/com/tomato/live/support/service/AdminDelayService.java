package com.tomato.live.support.service;

import com.tomato.live.common.error.ApiException;
import com.tomato.live.order.model.Order;
import com.tomato.live.order.model.OrderStatus;
import com.tomato.live.rider.model.RiderLocationSnapshot;
import com.tomato.live.rider.service.RiderLocationService;
import com.tomato.live.support.config.DelaySlaProperties;
import com.tomato.live.support.dto.AdminDelaysResponse;
import com.tomato.live.support.dto.AdminDelaysResponse.OrderDelayItem;
import com.tomato.live.support.dto.AdminDelaysResponse.Summary;
import com.tomato.live.support.model.DelayAssessment;
import com.tomato.live.support.model.DelayReason;
import com.tomato.live.support.repository.OrderDelayEvidenceRepository;
import com.tomato.live.support.repository.OrderDelayEvidenceRepository.OrderWithEvidence;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Deterministic operational delay aggregator over bounded active orders.
 * Performs 1 bounded SQL query + 1 pipelined Redis lookup. Never invokes Groq.
 */
@Service
public class AdminDelayService {

    private final OrderDelayEvidenceRepository evidenceRepository;
    private final RiderLocationService riderLocationService;
    private final DelayClassificationService delayService;
    private final DelaySlaProperties slaProperties;
    private final Clock clock;

    public AdminDelayService(
            OrderDelayEvidenceRepository evidenceRepository,
            RiderLocationService riderLocationService,
            DelayClassificationService delayService,
            DelaySlaProperties slaProperties,
            Clock clock
    ) {
        this.evidenceRepository = evidenceRepository;
        this.riderLocationService = riderLocationService;
        this.delayService = delayService;
        this.slaProperties = slaProperties;
        this.clock = clock;
    }

    public AdminDelaysResponse getDelaySummary(
            String reasonFilterRaw,
            String statusFilterRaw,
            Boolean isDelayedFilter,
            int page,
            int size
    ) {
        if (page < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "page must be >= 0");
        }
        if (size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "size must be between 1 and 100");
        }

        OrderStatus statusFilter = parseStatus(statusFilterRaw);
        DelayReason reasonFilter = parseReason(reasonFilterRaw);

        int maxScan = slaProperties.adminMaxScanLimit();
        List<OrderWithEvidence> rows = evidenceRepository.findActiveOrdersWithEvidence(statusFilter, maxScan);
        long totalMatchingScope = evidenceRepository.countActiveOrders(statusFilter);
        boolean truncated = totalMatchingScope > rows.size();

        Set<UUID> riderIds = rows.stream()
                .map(r -> r.order().assignedRiderId())
                .filter(id -> id != null)
                .collect(Collectors.toSet());

        boolean storeUnavailable = false;
        Map<UUID, RiderLocationSnapshot> locations = Map.of();
        if (!riderIds.isEmpty()) {
            try {
                locations = riderLocationService.getLatestRiderLocations(riderIds);
            } catch (ApiException ex) {
                storeUnavailable = true;
            }
        }

        Instant now = clock.instant();
        long delayedCount = 0;
        long onTimeCount = 0;
        long unknownCount = 0;
        Map<String, Long> byReason = new LinkedHashMap<>();
        List<OrderDelayItem> filteredItems = new ArrayList<>();

        for (OrderWithEvidence row : rows) {
            Order order = row.order();
            RiderLocationSnapshot loc = order.assignedRiderId() == null ? null : locations.get(order.assignedRiderId());
            DelayAssessment assessment = delayService.classify(order, row.evidence(), loc, storeUnavailable, now);

            // Summary counts represent the full bounded scan scope (NOT just the requested page).
            if (assessment.isDelayed()) {
                delayedCount++;
            } else if (assessment.reason() == DelayReason.UNKNOWN) {
                unknownCount++;
            } else {
                onTimeCount++;
            }
            byReason.merge(assessment.reason().name(), 1L, Long::sum);

            if (reasonFilter != null && assessment.reason() != reasonFilter) {
                continue;
            }
            if (isDelayedFilter != null && assessment.isDelayed() != isDelayedFilter) {
                continue;
            }
            filteredItems.add(new OrderDelayItem(
                    order.id().toString(),
                    order.status().name(),
                    assessment.reason().name(),
                    assessment.isDelayed(),
                    assessment.elapsedSeconds(),
                    assessment.thresholdSeconds(),
                    assessment.evidenceSummary()
            ));
        }

        int fromIndex = Math.min(page * size, filteredItems.size());
        int toIndex = Math.min(fromIndex + size, filteredItems.size());
        List<OrderDelayItem> pageItems = filteredItems.subList(fromIndex, toIndex);

        return new AdminDelaysResponse(
                new Summary(rows.size(), delayedCount, onTimeCount, unknownCount),
                byReason,
                pageItems,
                page,
                size,
                filteredItems.size(),
                truncated
        );
    }

    private OrderStatus parseStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return OrderStatus.fromValue(raw)
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Invalid status filter"));
    }

    private DelayReason parseReason(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return DelayReason.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Invalid reason filter");
        }
    }
}
