package com.tomato.live.dispatch.model;

import java.time.Instant;
import java.util.UUID;

public record DispatchJob(
        UUID orderId,
        DispatchJobStatus status,
        Instant nextAttemptAt,
        UUID claimToken,
        Instant leaseUntil,
        int attemptCount,
        int dispatchRound,
        String lastErrorCode,
        Instant createdAt,
        Instant updatedAt
) {
}
