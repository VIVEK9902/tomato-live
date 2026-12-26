package com.tomato.live.actor.service;

import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.actor.repository.ActorRepository;
import com.tomato.live.actor.repository.ActorRepository.NewActorRow;
import com.tomato.live.actor.repository.ActorRepository.NewCustomerProfileRow;
import com.tomato.live.actor.repository.ActorRepository.NewRestaurantProfileRow;
import com.tomato.live.actor.repository.ActorRepository.NewRiderProfileRow;
import com.tomato.live.common.validation.GeoValidation;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Transactional batch actor provisioning.
 * Note: Initial rider coordinate seeding into Redis GEO is intentionally deferred to Phase 06;
 * the generated rider UUIDs are returned here so Phase 06 can seed presence after commit
 * without changing the POST /api/eval/actors contract.
 */
@Service
public class ActorProvisioningService {

    private static final double GOLDEN_ANGLE_RAD = Math.PI * (3.0 - Math.sqrt(5.0));
    private static final double MAX_OFFSET_DEG = 0.015; // ~1.6 km around requested center

    public record ProvisionedActor(UUID id, ActorRole role, String displayName, Integer capacity) {
    }

    public record ProvisionedBatch(
            List<ProvisionedActor> riders,
            List<ProvisionedActor> restaurants,
            List<ProvisionedActor> customers
    ) {
    }

    private final ActorRepository actorRepository;

    public ActorProvisioningService(ActorRepository actorRepository) {
        this.actorRepository = actorRepository;
    }

    @Transactional
    public ProvisionedBatch provisionEvaluationBatch(
            int riderCount,
            int restaurantCount,
            int customerCount,
            double centerLat,
            double centerLng,
            int riderCapacity
    ) {
        int totalActors = riderCount + restaurantCount + customerCount;
        List<NewActorRow> actorRows = new ArrayList<>(totalActors);
        List<NewRiderProfileRow> riderProfileRows = new ArrayList<>(riderCount);
        List<NewRestaurantProfileRow> restaurantProfileRows = new ArrayList<>(restaurantCount);
        List<NewCustomerProfileRow> customerProfileRows = new ArrayList<>(customerCount);

        List<ProvisionedActor> riders = new ArrayList<>(riderCount);
        List<ProvisionedActor> restaurants = new ArrayList<>(restaurantCount);
        List<ProvisionedActor> customers = new ArrayList<>(customerCount);

        double baseAngle = ThreadLocalRandom.current().nextDouble(0.0, 2.0 * Math.PI);
        double cosLat = Math.max(0.2, Math.cos(Math.toRadians(centerLat)));

        for (int i = 0; i < riderCount; i++) {
            UUID id = UUID.randomUUID();
            String displayName = "Rider-" + shortSuffix(id);
            actorRows.add(new NewActorRow(id, ActorRole.RIDER, displayName));
            riderProfileRows.add(new NewRiderProfileRow(id, riderCapacity));
            riders.add(new ProvisionedActor(id, ActorRole.RIDER, displayName, riderCapacity));
        }

        for (int i = 0; i < restaurantCount; i++) {
            UUID id = UUID.randomUUID();
            String displayName = "Restaurant-" + shortSuffix(id);
            BigDecimal[] coords = nearbyCoordinate(centerLat, centerLng, cosLat, baseAngle, i, Math.max(1, restaurantCount));
            actorRows.add(new NewActorRow(id, ActorRole.RESTAURANT, displayName));
            restaurantProfileRows.add(new NewRestaurantProfileRow(id, displayName, coords[0], coords[1]));
            restaurants.add(new ProvisionedActor(id, ActorRole.RESTAURANT, displayName, null));
        }

        for (int i = 0; i < customerCount; i++) {
            UUID id = UUID.randomUUID();
            String displayName = "Customer-" + shortSuffix(id);
            BigDecimal[] coords = nearbyCoordinate(
                    centerLat,
                    centerLng,
                    cosLat,
                    baseAngle + 1.0,
                    i,
                    Math.max(1, customerCount)
            );
            actorRows.add(new NewActorRow(id, ActorRole.CUSTOMER, displayName));
            customerProfileRows.add(new NewCustomerProfileRow(id, coords[0], coords[1]));
            customers.add(new ProvisionedActor(id, ActorRole.CUSTOMER, displayName, null));
        }

        actorRepository.batchInsertActors(actorRows);
        actorRepository.batchInsertRiderProfiles(riderProfileRows);
        actorRepository.batchInsertRestaurantProfiles(restaurantProfileRows);
        actorRepository.batchInsertCustomerProfiles(customerProfileRows);

        return new ProvisionedBatch(riders, restaurants, customers);
    }

    @Transactional
    public ProvisionedActor createAdmin(String displayName) {
        String effectiveName = (displayName == null || displayName.isBlank())
                ? "Admin-" + shortSuffix(UUID.randomUUID())
                : displayName.trim();
        UUID id = UUID.randomUUID();
        actorRepository.insertAdminActor(id, effectiveName);
        return new ProvisionedActor(id, ActorRole.ADMIN, effectiveName, null);
    }

    private BigDecimal[] nearbyCoordinate(
            double centerLat,
            double centerLng,
            double cosLat,
            double baseAngle,
            int index,
            int count
    ) {
        double radiusFraction = Math.sqrt((index + 0.5) / count);
        double radius = MAX_OFFSET_DEG * radiusFraction;
        double angle = baseAngle + (index * GOLDEN_ANGLE_RAD);
        double lat = GeoValidation.clampLatitude(centerLat + radius * Math.sin(angle));
        double lng = GeoValidation.normalizeLongitude(centerLng + (radius * Math.cos(angle)) / cosLat);
        return new BigDecimal[]{GeoValidation.toCoordinate(lat), GeoValidation.toCoordinate(lng)};
    }

    private String shortSuffix(UUID id) {
        return id.toString().substring(0, 8);
    }
}
