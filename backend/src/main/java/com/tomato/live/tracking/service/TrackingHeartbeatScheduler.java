package com.tomato.live.tracking.service;

import com.tomato.live.tracking.config.TrackingProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Single shared scheduler for SSE heartbeats and offline/JWT/deactivation reconciliation.
 */
@Component
public class TrackingHeartbeatScheduler {

    private static final Logger log = LoggerFactory.getLogger(TrackingHeartbeatScheduler.class);

    private final TrackingService trackingService;
    private final TrackingProperties properties;

    public TrackingHeartbeatScheduler(TrackingService trackingService, TrackingProperties properties) {
        this.trackingService = trackingService;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${tomato.tracking.heartbeat-interval-ms:15000}")
    public void sendHeartbeats() {
        if (!properties.schedulerEnabled()) {
            return;
        }
        try {
            trackingService.sendHeartbeats();
        } catch (Exception ex) {
            log.warn("SSE heartbeat sweep skipped: {}", ex.getClass().getSimpleName());
        }
    }

    @Scheduled(fixedDelayString = "${tomato.tracking.reconcile-interval-ms:10000}")
    public void reconcileSubscriptions() {
        if (!properties.schedulerEnabled()) {
            return;
        }
        try {
            trackingService.reconcileActiveSubscriptions();
        } catch (Exception ex) {
            log.warn("SSE reconciliation sweep skipped: {}", ex.getClass().getSimpleName());
        }
    }
}
