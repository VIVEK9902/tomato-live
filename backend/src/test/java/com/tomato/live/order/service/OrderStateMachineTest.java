package com.tomato.live.order.service;

import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.auth.model.AuthenticatedActor;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.order.model.Order;
import com.tomato.live.order.model.OrderStatus;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderStateMachineTest {

    private final OrderStateMachine machine = new OrderStateMachine();

    private final UUID customerId = UUID.randomUUID();
    private final UUID otherCustomerId = UUID.randomUUID();
    private final UUID restaurantId = UUID.randomUUID();
    private final UUID otherRestaurantId = UUID.randomUUID();
    private final UUID riderId = UUID.randomUUID();
    private final UUID otherRiderId = UUID.randomUUID();
    private final UUID adminId = UUID.randomUUID();

    private final AuthenticatedActor customer = new AuthenticatedActor(customerId, ActorRole.CUSTOMER, "Cust", null);
    private final AuthenticatedActor otherCustomer = new AuthenticatedActor(otherCustomerId, ActorRole.CUSTOMER, "OtherCust", null);
    private final AuthenticatedActor restaurant = new AuthenticatedActor(restaurantId, ActorRole.RESTAURANT, "Rest", null);
    private final AuthenticatedActor otherRestaurant = new AuthenticatedActor(otherRestaurantId, ActorRole.RESTAURANT, "OtherRest", null);
    private final AuthenticatedActor rider = new AuthenticatedActor(riderId, ActorRole.RIDER, "Rider", 2);
    private final AuthenticatedActor otherRider = new AuthenticatedActor(otherRiderId, ActorRole.RIDER, "OtherRider", 2);
    private final AuthenticatedActor admin = new AuthenticatedActor(adminId, ActorRole.ADMIN, "Admin", null);

    @Test
    void allowsOnlyDocumentedEdgesAcrossAll36Pairs() {
        Set<String> legal = Set.of(
                "PLACED->ACCEPTED",
                "PLACED->CANCELLED",
                "ACCEPTED->READY",
                "ACCEPTED->CANCELLED",
                "READY->PICKED_UP",
                "READY->CANCELLED",
                "PICKED_UP->DELIVERED"
        );
        for (OrderStatus from : OrderStatus.values()) {
            for (OrderStatus to : OrderStatus.values()) {
                boolean expected = legal.contains(from + "->" + to);
                assertThat(machine.isAllowedEdge(from, to))
                        .as("edge %s -> %s", from, to)
                        .isEqualTo(expected);
            }
        }
    }

    @Test
    void enforcesPaymentGateOnAccept() {
        Order unpaid = order(OrderStatus.PLACED, null, null);
        assertThatThrownBy(() -> machine.validateTransition(unpaid, OrderStatus.ACCEPTED, restaurant))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(api.getCode()).isEqualTo("PAYMENT_REQUIRED");
                });

        Order paid = order(OrderStatus.PLACED, Instant.now(), null);
        assertThatCode(() -> machine.validateTransition(paid, OrderStatus.ACCEPTED, restaurant))
                .doesNotThrowAnyException();
    }

    @Test
    void enforcesOwnershipBeforeLeakingPaymentState() {
        Order unpaid = order(OrderStatus.PLACED, null, null);
        assertThatThrownBy(() -> machine.validateTransition(unpaid, OrderStatus.ACCEPTED, otherRestaurant))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

        assertThatThrownBy(() -> machine.validateTransition(unpaid, OrderStatus.ACCEPTED, customer))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

        assertThatThrownBy(() -> machine.validateTransition(unpaid, OrderStatus.ACCEPTED, admin))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void enforcesRiderAssignmentOnPickupAndDelivery() {
        Order readyUnassigned = order(OrderStatus.READY, Instant.now(), null);
        assertThatThrownBy(() -> machine.validateTransition(readyUnassigned, OrderStatus.PICKED_UP, rider))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(api.getCode()).isEqualTo("RIDER_NOT_ASSIGNED");
                });

        Order readyAssigned = order(OrderStatus.READY, Instant.now(), riderId);
        assertThatCode(() -> machine.validateTransition(readyAssigned, OrderStatus.PICKED_UP, rider))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> machine.validateTransition(readyAssigned, OrderStatus.PICKED_UP, otherRider))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

        Order pickedUp = order(OrderStatus.PICKED_UP, Instant.now(), riderId);
        assertThatCode(() -> machine.validateTransition(pickedUp, OrderStatus.DELIVERED, rider))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> machine.validateTransition(pickedUp, OrderStatus.DELIVERED, otherRider))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void enforcesCancellationRulesByRoleAndState() {
        assertThatCode(() -> machine.validateTransition(order(OrderStatus.PLACED, null, null), OrderStatus.CANCELLED, customer))
                .doesNotThrowAnyException();
        assertThatCode(() -> machine.validateTransition(order(OrderStatus.ACCEPTED, Instant.now(), null), OrderStatus.CANCELLED, customer))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> machine.validateTransition(order(OrderStatus.READY, Instant.now(), null), OrderStatus.CANCELLED, customer))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> machine.validateTransition(order(OrderStatus.PLACED, null, null), OrderStatus.CANCELLED, otherCustomer))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

        assertThatCode(() -> machine.validateTransition(order(OrderStatus.READY, Instant.now(), null), OrderStatus.CANCELLED, restaurant))
                .doesNotThrowAnyException();
        assertThatCode(() -> machine.validateTransition(order(OrderStatus.READY, Instant.now(), riderId), OrderStatus.CANCELLED, admin))
                .doesNotThrowAnyException();

        assertThatThrownBy(() -> machine.validateTransition(order(OrderStatus.PICKED_UP, Instant.now(), riderId), OrderStatus.CANCELLED, admin))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("INVALID_TRANSITION"));
        assertThatThrownBy(() -> machine.validateTransition(order(OrderStatus.DELIVERED, Instant.now(), riderId), OrderStatus.CANCELLED, restaurant))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("INVALID_TRANSITION"));
        assertThatThrownBy(() -> machine.validateTransition(order(OrderStatus.PLACED, null, null), OrderStatus.CANCELLED, rider))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    private Order order(OrderStatus status, Instant paidAt, UUID assignedRider) {
        Instant now = Instant.now();
        return new Order(
                UUID.randomUUID(),
                customerId,
                restaurantId,
                assignedRider,
                status,
                new BigDecimal("250.00"),
                paidAt,
                16.5062,
                80.6480,
                16.5100,
                80.6500,
                now,
                now,
                status == OrderStatus.PLACED ? null : now,
                status == OrderStatus.READY || status == OrderStatus.PICKED_UP || status == OrderStatus.DELIVERED ? now : null,
                status == OrderStatus.PICKED_UP || status == OrderStatus.DELIVERED ? now : null,
                status == OrderStatus.DELIVERED ? now : null,
                status == OrderStatus.CANCELLED ? now : null,
                null,
                1L
        );
    }
}
