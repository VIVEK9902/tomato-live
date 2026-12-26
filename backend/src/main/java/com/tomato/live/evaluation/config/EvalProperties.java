package com.tomato.live.evaluation.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "tomato.eval")
public record EvalProperties(
        boolean enabled,
        int maxRiders,
        int maxRestaurants,
        int maxCustomers,
        int maxTotalActors,
        int maxRiderCapacity
) {
}
