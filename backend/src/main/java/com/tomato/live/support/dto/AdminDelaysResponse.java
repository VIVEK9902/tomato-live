package com.tomato.live.support.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

@Schema(name = "AdminDelaysResponse", description = "Deterministic operational delay summary over bounded active orders (zero AI calls).")
public record AdminDelaysResponse(
        Summary summary,
        Map<String, Long> by_reason,
        List<OrderDelayItem> orders,
        int page,
        int size,
        long total_matching,
        boolean summary_truncated
) {
    @Schema(name = "AdminDelaySummary")
    public record Summary(
            long total_active_orders,
            long delayed_orders,
            long on_time_orders,
            long unknown_orders
    ) {
    }

    @Schema(name = "AdminDelayOrderItem")
    public record OrderDelayItem(
            String order_id,
            String status,
            String reason,
            boolean is_delayed,
            Long elapsed_seconds,
            Long threshold_seconds,
            String evidence_summary
    ) {
    }
}
