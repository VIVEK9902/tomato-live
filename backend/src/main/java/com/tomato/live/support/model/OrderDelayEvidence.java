package com.tomato.live.support.model;

import java.time.Instant;

public record OrderDelayEvidence(
        String dispatchJobStatus,
        String dispatchLastErrorCode,
        int dispatchAttemptCount,
        int dispatchRound,
        Instant assignedAt,
        Instant assignmentReleasedAt,
        int expiredOfferCount,
        boolean hasPendingOffer
) {
    public static OrderDelayEvidence empty() {
        return new OrderDelayEvidence(null, null, 0, 0, null, null, 0, false);
    }
}
