package com.tomato.live.common.validation;

import com.tomato.live.common.error.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GeoValidationTest {

    @Test
    void acceptsValidRedisGeoBounds() {
        assertThatCode(() -> GeoValidation.requireValidRedisGeoCoordinates(16.5062, 80.6480))
                .doesNotThrowAnyException();
        assertThatCode(() -> GeoValidation.requireValidRedisGeoCoordinates(85.05112878, 180.0))
                .doesNotThrowAnyException();
        assertThatCode(() -> GeoValidation.requireValidRedisGeoCoordinates(-85.05112878, -180.0))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsNullNonFiniteAndOutOfBoundsRedisGeoCoordinates() {
        assertInvalid(null, 80.6);
        assertInvalid(16.5, null);
        assertInvalid(Double.NaN, 80.6);
        assertInvalid(16.5, Double.POSITIVE_INFINITY);
        assertInvalid(16.5, Double.NEGATIVE_INFINITY);
        assertInvalid(85.06, 80.6);
        assertInvalid(-86.0, 80.6);
        assertInvalid(16.5, 180.01);
        assertInvalid(16.5, -180.01);
    }

    private void assertInvalid(Double lat, Double lng) {
        assertThatThrownBy(() -> GeoValidation.requireValidRedisGeoCoordinates(lat, lng))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(api.getCode()).isEqualTo("INVALID_LOCATION");
                });
    }
}
