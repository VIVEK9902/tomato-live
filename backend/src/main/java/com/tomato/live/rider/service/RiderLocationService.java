package com.tomato.live.rider.service;

import com.tomato.live.rider.config.RiderLocationProperties;
import com.tomato.live.rider.model.NearbyRider;
import com.tomato.live.rider.model.RiderLocationSnapshot;
import com.tomato.live.rider.model.RiderLocationUpdatedEvent;
import com.tomato.live.rider.store.RiderLocationStore;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class RiderLocationService {

    private final RiderLocationStore locationStore;
    private final RiderLocationProperties properties;
    private final ApplicationEventPublisher eventPublisher;

    public RiderLocationService(
            RiderLocationStore locationStore,
            RiderLocationProperties properties,
            ApplicationEventPublisher eventPublisher
    ) {
        this.locationStore = locationStore;
        this.properties = properties;
        this.eventPublisher = eventPublisher;
    }

    public RiderLocationSnapshot recordLocation(UUID riderId, double lat, double lng) {
        RiderLocationSnapshot saved = locationStore.updateLocation(riderId, lat, lng);
        // Publish in-process only after successful Redis persistence (Phase 09 SSE hook).
        eventPublisher.publishEvent(new RiderLocationUpdatedEvent(
                saved.riderId(),
                saved.lat(),
                saved.lng(),
                saved.updatedAt()
        ));
        return saved;
    }

    public Optional<RiderLocationSnapshot> getLatestRiderLocation(UUID riderId) {
        return locationStore.getLatestRiderLocation(riderId);
    }

    public java.util.Map<UUID, RiderLocationSnapshot> getLatestRiderLocations(java.util.Collection<UUID> riderIds) {
        return locationStore.getLatestRiderLocations(riderIds);
    }

    public List<NearbyRider> findNearbyOnlineRiders(double lat, double lng, double radiusKm, int limit) {
        return locationStore.findNearbyOnlineRiders(lat, lng, radiusKm, limit);
    }

    public List<NearbyRider> findNearbyOnlineRiders(double lat, double lng, int limit) {
        return locationStore.findNearbyOnlineRiders(lat, lng, properties.defaultSearchRadiusKm(), limit);
    }
}
