package com.tomato.live.common.validation;

import com.tomato.live.common.error.ApiException;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class GeoValidation {

    public static final double MIN_LATITUDE = -90.0;
    public static final double MAX_LATITUDE = 90.0;
    public static final double MIN_LONGITUDE = -180.0;
    public static final double MAX_LONGITUDE = 180.0;
    // Redis GEO uses Web Mercator projection bounds for latitude.
    public static final double REDIS_GEO_MIN_LATITUDE = -85.05112878;
    public static final double REDIS_GEO_MAX_LATITUDE = 85.05112878;

    private GeoValidation() {
    }

    public static void requireValidCoordinates(Double lat, Double lng) {
        if (lat == null || !Double.isFinite(lat) || lat < MIN_LATITUDE || lat > MAX_LATITUDE) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_FAILED",
                    "Latitude must be a finite number between -90 and 90"
            );
        }
        if (lng == null || !Double.isFinite(lng) || lng < MIN_LONGITUDE || lng > MAX_LONGITUDE) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_FAILED",
                    "Longitude must be a finite number between -180 and 180"
            );
        }
    }

    public static void requireValidRedisGeoCoordinates(Double lat, Double lng) {
        if (lat == null || !Double.isFinite(lat)
                || lat < REDIS_GEO_MIN_LATITUDE || lat > REDIS_GEO_MAX_LATITUDE) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_LOCATION",
                    "Latitude must be a finite number between -85.05112878 and 85.05112878"
            );
        }
        if (lng == null || !Double.isFinite(lng)
                || lng < MIN_LONGITUDE || lng > MAX_LONGITUDE) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_LOCATION",
                    "Longitude must be a finite number between -180 and 180"
            );
        }
    }

    public static double clampRedisGeoLatitude(double lat) {
        return Math.max(-85.0, Math.min(85.0, lat));
    }

    public static BigDecimal toCoordinate(double value) {
        return BigDecimal.valueOf(value).setScale(6, RoundingMode.HALF_UP);
    }

    public static double clampLatitude(double lat) {
        return Math.max(MIN_LATITUDE, Math.min(MAX_LATITUDE, lat));
    }

    public static double normalizeLongitude(double lng) {
        double wrapped = ((lng + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
        return Math.max(MIN_LONGITUDE, Math.min(MAX_LONGITUDE, wrapped));
    }
}
