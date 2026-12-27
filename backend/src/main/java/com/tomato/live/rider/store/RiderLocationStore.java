package com.tomato.live.rider.store;

import com.tomato.live.rider.model.NearbyRider;
import com.tomato.live.rider.model.RiderLocationSnapshot;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RiderLocationStore {

    record RiderSeedLocation(UUID riderId, double lat, double lng) {
    }

    RiderLocationSnapshot updateLocation(UUID riderId, double lat, double lng);

    void seedLocations(List<RiderSeedLocation> locations);

    void removeLocations(Collection<UUID> riderIds);

    Optional<RiderLocationSnapshot> getLatestRiderLocation(UUID riderId);

    java.util.Map<UUID, RiderLocationSnapshot> getLatestRiderLocations(Collection<UUID> riderIds);

    List<NearbyRider> findNearbyOnlineRiders(double lat, double lng, double radiusKm, int limit);

    int cleanupStaleRiders(int batchSize);
}
