package com.tomato.live.order.service;

import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.auth.model.AuthenticatedActor;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.order.model.Order;
import com.tomato.live.order.model.OrderStatus;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Single authoritative policy for legal order transitions, role/ownership checks,
 * payment gating, and rider assignment checks.
 */
@Component
public class OrderStateMachine {

    public void validateTransition(Order order, OrderStatus target, AuthenticatedActor actor) {
        if (target == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Invalid target order status");
        }
        OrderStatus current = order.status();

        // Check role/ownership before revealing conflict details (except unassigned rider pickup check).
        enforceActorPermission(order, target, actor);

        if (!isAllowedEdge(current, target)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "INVALID_TRANSITION",
                    "Cannot transition order from " + current + " to " + target
            );
        }

        if (current == OrderStatus.PLACED && target == OrderStatus.ACCEPTED && !order.isPaid()) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "PAYMENT_REQUIRED",
                    "Order must be paid before restaurant acceptance"
            );
        }

        if (target == OrderStatus.PICKED_UP && order.assignedRiderId() == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "RIDER_NOT_ASSIGNED",
                    "Order cannot be picked up without an assigned rider"
            );
        }
    }

    public boolean isAllowedEdge(OrderStatus from, OrderStatus to) {
        if (from == null || to == null || from.isTerminal()) {
            return false;
        }
        return switch (from) {
            case PLACED -> to == OrderStatus.ACCEPTED || to == OrderStatus.CANCELLED;
            case ACCEPTED -> to == OrderStatus.READY || to == OrderStatus.CANCELLED;
            case READY -> to == OrderStatus.PICKED_UP || to == OrderStatus.CANCELLED;
            case PICKED_UP -> to == OrderStatus.DELIVERED;
            case DELIVERED, CANCELLED -> false;
        };
    }

    private void enforceActorPermission(Order order, OrderStatus target, AuthenticatedActor actor) {
        ActorRole role = actor.role();
        switch (target) {
            case PLACED -> throw new ApiException(
                    HttpStatus.CONFLICT,
                    "INVALID_TRANSITION",
                    "Cannot transition order to PLACED"
            );
            case ACCEPTED, READY -> {
                if (role != ActorRole.RESTAURANT || !order.restaurantId().equals(actor.id())) {
                    throw new ApiException(
                            HttpStatus.FORBIDDEN,
                            "FORBIDDEN",
                            "Only the owning restaurant can perform this transition"
                    );
                }
            }
            case PICKED_UP -> {
                if (role != ActorRole.RIDER) {
                    throw new ApiException(
                            HttpStatus.FORBIDDEN,
                            "FORBIDDEN",
                            "Only the assigned rider can mark an order PICKED_UP"
                    );
                }
                if (order.assignedRiderId() == null) {
                    if (order.status() != OrderStatus.READY) {
                        throw new ApiException(
                                HttpStatus.CONFLICT,
                                "INVALID_TRANSITION",
                                "Cannot transition order from " + order.status() + " to PICKED_UP"
                        );
                    }
                    throw new ApiException(
                            HttpStatus.CONFLICT,
                            "RIDER_NOT_ASSIGNED",
                            "Order cannot be picked up without an assigned rider"
                    );
                }
                if (!order.assignedRiderId().equals(actor.id())) {
                    throw new ApiException(
                            HttpStatus.FORBIDDEN,
                            "FORBIDDEN",
                            "Only the assigned rider can mark an order PICKED_UP"
                    );
                }
            }
            case DELIVERED -> {
                if (role != ActorRole.RIDER
                        || order.assignedRiderId() == null
                        || !order.assignedRiderId().equals(actor.id())) {
                    throw new ApiException(
                            HttpStatus.FORBIDDEN,
                            "FORBIDDEN",
                            "Only the assigned rider can mark an order DELIVERED"
                    );
                }
            }
            case CANCELLED -> enforceCancelPermission(order, actor);
        }
    }

    private void enforceCancelPermission(Order order, AuthenticatedActor actor) {
        switch (actor.role()) {
            case ADMIN -> {
                // Admin may cancel before pickup; terminal/PICKED_UP rejected by isAllowedEdge.
            }
            case RESTAURANT -> {
                if (!order.restaurantId().equals(actor.id())) {
                    throw new ApiException(
                            HttpStatus.FORBIDDEN,
                            "FORBIDDEN",
                            "Only the owning restaurant can cancel this order"
                    );
                }
            }
            case CUSTOMER -> {
                if (!order.customerId().equals(actor.id())) {
                    throw new ApiException(
                            HttpStatus.FORBIDDEN,
                            "FORBIDDEN",
                            "Only the owning customer can cancel this order"
                    );
                }
                if (order.status() == OrderStatus.READY) {
                    throw new ApiException(
                            HttpStatus.FORBIDDEN,
                            "FORBIDDEN",
                            "Customers cannot cancel orders once READY"
                    );
                }
            }
            case RIDER -> throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "FORBIDDEN",
                    "Riders cannot cancel orders"
            );
        }
    }
}
