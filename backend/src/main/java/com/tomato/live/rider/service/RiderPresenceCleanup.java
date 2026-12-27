package com.tomato.live.rider.service;

import com.tomato.live.rider.config.RiderLocationProperties;
import com.tomato.live.rider.store.RiderLocationStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodically removes stale rider GEO members in bounded batches.
 * Each removal re-checks Redis TIME atomically inside cleanup_stale_rider.lua,
 * so concurrent fresh pings are never deleted and multi-instance runs stay safe.
 */
@Component
public class RiderPresenceCleanup {

    private static final Logger log = LoggerFactory.getLogger(RiderPresenceCleanup.class);

    private final RiderLocationStore locationStore;
    private final RiderLocationProperties properties;

    public RiderPresenceCleanup(RiderLocationStore locationStore, RiderLocationProperties properties) {
        this.locationStore = locationStore;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${tomato.rider.cleanup-interval-ms:10000}")
    public void sweepStaleRiders() {
        if (!properties.cleanupEnabled()) {
            return;
        }
        try {
            int removed = locationStore.cleanupStaleRiders(properties.cleanupBatchSize());
            if (removed > 0) {
                log.debug("Cleaned up {} stale rider location entries", removed);
            }
        } catch (Exception ex) {
            log.warn("Stale rider cleanup skipped due to error: {}", ex.getClass().getSimpleName());
        }
    }
}
