package com.tomato.live.tracking.service;

import com.tomato.live.order.model.Order;
import com.tomato.live.order.model.OrderStatus;
import com.tomato.live.rider.model.RiderLocationSnapshot;
import com.tomato.live.tracking.config.TrackingProperties;
import com.tomato.live.tracking.model.EtaResult;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class EtaServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-27T10:00:00Z");
    private static final double BASE_LAT = 16.5062;
    private static final double BASE_LNG = 80.6480;
    private static final double KM_PER_LAT_DEG = 111.19492664455873;

    private final TrackingProperties props = new TrackingProperties(
            1_800_000L, 15_000L, 10_000L, 1000, 10, 4, 256,
            25.0, 1.25, 90, false
    );
    private final EtaService etaService = new EtaService(props);

    @Test
    void haversineZeroForSameCoordinatesAndKnownDistance() {
        assertThat(GeoDistanceCalculator.haversineKm(BASE_LAT, BASE_LNG, BASE_LAT, BASE_LNG))
                .isCloseTo(0.0, within(1e-9));

        // 1 degree of latitude is ~111.195 km.
        double northOneDeg = GeoDistanceCalculator.haversineKm(0.0, 0.0, 1.0, 0.0);
        assertThat(northOneDeg).isCloseTo(111.195, within(0.05));

        // Lat/lng reversal check: 1 degree east at lat 60 is half the distance of 1 degree north.
        double eastAtLat60 = GeoDistanceCalculator.haversineKm(60.0, 0.0, 60.0, 1.0);
        assertThat(eastAtLat60).isCloseTo(55.597, within(0.1));
    }

    @Test
    void matchesReferenceFormulaPreAndPostPickup() {
        // Restaurant at base; customer 3 km north; rider 1 km south of restaurant.
        double restLat = BASE_LAT;
        double destLat = BASE_LAT + (3.0 / KM_PER_LAT_DEG);
        double riderLat = BASE_LAT - (1.0 / KM_PER_LAT_DEG);

        UUID riderId = UUID.randomUUID();
        RiderLocationSnapshot onlineLoc = new RiderLocationSnapshot(riderId, riderLat, BASE_LNG, NOW, true);

        // Pre-pickup READY: (1 + 3) * 1.25 = 5.0 km at 25 km/h = 720s + 90s handling = 810s.
        Order ready = order(OrderStatus.READY, riderId, restLat, BASE_LNG, destLat, BASE_LNG, null);
        EtaResult readyEta = etaService.estimate(ready, onlineLoc, NOW);
        assertThat(readyEta.etaAvailable()).isTrue();
        assertThat(readyEta.etaSeconds()).isEqualTo(810L);
        assertThat(readyEta.estimatedDeliveryAt()).isEqualTo(NOW.plusSeconds(810L));
        assertThat(readyEta.unavailableReason()).isNull();

        // Post-pickup PICKED_UP: rider now 3 km away from customer -> 3.0 * 1.25 = 3.75 km at 25 km/h = 540s (no handling).
        RiderLocationSnapshot atRest = new RiderLocationSnapshot(riderId, restLat, BASE_LNG, NOW, true);
        Order pickedUp = order(OrderStatus.PICKED_UP, riderId, restLat, BASE_LNG, destLat, BASE_LNG, null);
        EtaResult pickedEta = etaService.estimate(pickedUp, atRest, NOW);
        assertThat(pickedEta.etaAvailable()).isTrue();
        assertThat(pickedEta.etaSeconds()).isEqualTo(540L);
        assertThat(pickedEta.estimatedDeliveryAt()).isEqualTo(NOW.plusSeconds(540L));
    }

    @Test
    void etaDecreasesWhenMovingCloserAndIncreasesWhenMovingFarther() {
        UUID riderId = UUID.randomUUID();
        double destLat = BASE_LAT + (4.0 / KM_PER_LAT_DEG);
        Order pickedUp = order(OrderStatus.PICKED_UP, riderId, BASE_LAT, BASE_LNG, destLat, BASE_LNG, null);

        EtaResult far = etaService.estimate(pickedUp,
                new RiderLocationSnapshot(riderId, BASE_LAT, BASE_LNG, NOW, true), NOW);
        EtaResult closer = etaService.estimate(pickedUp,
                new RiderLocationSnapshot(riderId, BASE_LAT + (2.0 / KM_PER_LAT_DEG), BASE_LNG, NOW, true), NOW);
        EtaResult farther = etaService.estimate(pickedUp,
                new RiderLocationSnapshot(riderId, BASE_LAT - (1.0 / KM_PER_LAT_DEG), BASE_LNG, NOW, true), NOW);

        assertThat(closer.etaSeconds()).isLessThan(far.etaSeconds());
        assertThat(farther.etaSeconds()).isGreaterThan(far.etaSeconds());
    }

    @Test
    void handlesAllNineLifecycleAndAvailabilityCases() {
        UUID riderId = UUID.randomUUID();
        RiderLocationSnapshot online = new RiderLocationSnapshot(riderId, BASE_LAT, BASE_LNG, NOW, true);
        RiderLocationSnapshot offline = new RiderLocationSnapshot(riderId, BASE_LAT, BASE_LNG, NOW.minusSeconds(90), false);
        Instant deliveredAt = NOW.minusSeconds(30);

        assertUnavailable(etaService.estimate(order(OrderStatus.PLACED, null, BASE_LAT, BASE_LNG, BASE_LAT, BASE_LNG, null), null, NOW), "ORDER_NOT_ACCEPTED");
        assertUnavailable(etaService.estimate(order(OrderStatus.ACCEPTED, null, BASE_LAT, BASE_LNG, BASE_LAT, BASE_LNG, null), null, NOW), "PREPARING");
        assertUnavailable(etaService.estimate(order(OrderStatus.CANCELLED, riderId, BASE_LAT, BASE_LNG, BASE_LAT, BASE_LNG, null), online, NOW), "ORDER_CANCELLED");

        EtaResult delivered = etaService.estimate(order(OrderStatus.DELIVERED, riderId, BASE_LAT, BASE_LNG, BASE_LAT, BASE_LNG, deliveredAt), online, NOW);
        assertThat(delivered.etaAvailable()).isTrue();
        assertThat(delivered.etaSeconds()).isZero();
        assertThat(delivered.estimatedDeliveryAt()).isEqualTo(deliveredAt);

        assertUnavailable(etaService.estimate(order(OrderStatus.READY, null, BASE_LAT, BASE_LNG, BASE_LAT, BASE_LNG, null), null, NOW), "AWAITING_RIDER");
        assertUnavailable(etaService.estimate(order(OrderStatus.READY, riderId, BASE_LAT, BASE_LNG, BASE_LAT, BASE_LNG, null), null, NOW, false), "LOCATION_UNAVAILABLE");
        assertUnavailable(etaService.estimate(order(OrderStatus.READY, riderId, BASE_LAT, BASE_LNG, BASE_LAT, BASE_LNG, null), online, NOW, true), "LOCATION_UNAVAILABLE");
        assertUnavailable(etaService.estimate(order(OrderStatus.READY, riderId, BASE_LAT, BASE_LNG, BASE_LAT, BASE_LNG, null), offline, NOW), "RIDER_LOCATION_STALE");

        assertUnavailable(etaService.estimate(order(OrderStatus.PICKED_UP, riderId, BASE_LAT, BASE_LNG, BASE_LAT, BASE_LNG, null), null, NOW, false), "LOCATION_UNAVAILABLE");
        assertUnavailable(etaService.estimate(order(OrderStatus.PICKED_UP, riderId, BASE_LAT, BASE_LNG, BASE_LAT, BASE_LNG, null), online, NOW, true), "LOCATION_UNAVAILABLE");
        assertUnavailable(etaService.estimate(order(OrderStatus.PICKED_UP, riderId, BASE_LAT, BASE_LNG, BASE_LAT, BASE_LNG, null), offline, NOW), "RIDER_LOCATION_STALE");
    }

    @Test
    void validatesTrackingProperties() {
        assertThatThrownBy(() -> new TrackingProperties(0, 15000, 10000, 100, 5, 2, 64, 25.0, 1.25, 90, true).validate())
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new TrackingProperties(1000, 15000, 10000, 100, 5, 2, 64, 0.0, 1.25, 90, true).validate())
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new TrackingProperties(1000, 15000, 10000, 100, 5, 2, 64, 25.0, 0.9, 90, true).validate())
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new TrackingProperties(1000, 15000, 10000, 100, 5, 2, 64, 25.0, 1.25, -1, true).validate())
                .isInstanceOf(IllegalStateException.class);
    }

    private void assertUnavailable(EtaResult result, String expectedReason) {
        assertThat(result.etaAvailable()).isFalse();
        assertThat(result.etaSeconds()).isNull();
        assertThat(result.estimatedDeliveryAt()).isNull();
        assertThat(result.unavailableReason()).isEqualTo(expectedReason);
    }

    private Order order(
            OrderStatus status,
            UUID riderId,
            double pickupLat,
            double pickupLng,
            double deliveryLat,
            double deliveryLng,
            Instant deliveredAt
    ) {
        return new Order(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                riderId,
                status,
                new BigDecimal("250.00"),
                NOW,
                pickupLat,
                pickupLng,
                deliveryLat,
                deliveryLng,
                NOW,
                NOW,
                NOW,
                NOW,
                status == OrderStatus.PICKED_UP || status == OrderStatus.DELIVERED ? NOW : null,
                deliveredAt,
                status == OrderStatus.CANCELLED ? NOW : null,
                null,
                1L
        );
    }
}
