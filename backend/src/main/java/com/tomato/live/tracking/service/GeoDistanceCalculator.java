package com.tomato.live.tracking.service;

/**
 * Great-circle Haversine distance calculator.
 * Parameters are explicitly (latitude, longitude) in decimal degrees.
 */
public final class GeoDistanceCalculator {

    private static final double EARTH_RADIUS_KM = 6371.0;

    private GeoDistanceCalculator() {
    }

    public static double haversineKm(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double rLat1 = Math.toRadians(lat1);
        double rLat2 = Math.toRadians(lat2);

        double sinLat = Math.sin(dLat / 2.0);
        double sinLng = Math.sin(dLng / 2.0);
        double a = sinLat * sinLat + Math.cos(rLat1) * Math.cos(rLat2) * sinLng * sinLng;
        double clamped = Math.min(1.0, Math.max(0.0, a));
        double c = 2.0 * Math.atan2(Math.sqrt(clamped), Math.sqrt(1.0 - clamped));
        return EARTH_RADIUS_KM * c;
    }
}
