package com.tomato.live.order.service;

import com.tomato.live.auth.model.AuthenticatedActor;
import com.tomato.live.order.model.Order;
import org.springframework.stereotype.Component;

@Component
public class OrderAuthorizationService {

    public boolean canRead(Order order, AuthenticatedActor actor) {
        return switch (actor.role()) {
            case ADMIN -> true;
            case CUSTOMER -> order.customerId().equals(actor.id());
            case RESTAURANT -> order.restaurantId().equals(actor.id());
            case RIDER -> order.assignedRiderId() != null && order.assignedRiderId().equals(actor.id());
        };
    }
}
