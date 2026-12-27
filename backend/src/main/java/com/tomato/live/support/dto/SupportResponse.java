package com.tomato.live.support.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

@Schema(name = "SupportResponse", description = "Grounded customer support response backed by live order, tracking, and delay evidence.")
public record SupportResponse(
        String order_id,
        String question,
        String answer,
        String status,
        Long eta_seconds,
        boolean eta_available,
        String eta_unavailable_reason,
        String delay_reason,
        boolean is_delayed,
        String mode,
        List<String> tools_used,
        Instant answered_at
) {
}
