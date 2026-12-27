package com.tomato.live.support.model;

import java.time.Instant;

public record DelayAssessment(
        DelayReason reason,
        boolean isDelayed,
        Long elapsedSeconds,
        Long thresholdSeconds,
        String evidenceSummary,
        Instant assessedAt
) {
}
