package com.tomato.live.order.controller;

import com.tomato.live.auth.security.CurrentActor;
import com.tomato.live.common.error.ApiErrorResponse;
import com.tomato.live.order.dto.CreateOrderRequest;
import com.tomato.live.order.dto.OrderPageResponse;
import com.tomato.live.order.dto.OrderResponse;
import com.tomato.live.order.dto.UpdateOrderStatusRequest;
import com.tomato.live.order.service.OrderService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/orders")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Orders", description = "Idempotent order placement, ownership-scoped reads, and legal state transitions")
public class OrderController {

    private final OrderService orderService;
    private final CurrentActor currentActor;

    public OrderController(OrderService orderService, CurrentActor currentActor) {
        this.orderService = orderService;
        this.currentActor = currentActor;
    }

    @PostMapping
    @Operation(
            summary = "Create order (idempotent)",
            description = "Creates a PLACED order for the authenticated CUSTOMER using the required Idempotency-Key header. Same customer/key/payload replays the original 201 creation snapshot even after later status changes; different payload returns 409 IDEMPOTENCY_KEY_REUSED. Real commerce deployments must price items server-side instead of trusting client totals."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Order created (or original creation response replayed)"),
            @ApiResponse(responseCode = "400", description = "Missing header or validation error",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Authentication required",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "Only CUSTOMER actors may create orders",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Restaurant not found",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "Idempotency-Key reused with different payload",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class),
                            examples = @ExampleObject(value = "{\"error\":{\"code\":\"IDEMPOTENCY_KEY_REUSED\",\"message\":\"Idempotency-Key was already used with a different request payload\",\"request_id\":\"req-123\"}}")))
    })
    public ResponseEntity<OrderResponse> createOrder(
            @Parameter(name = "Idempotency-Key", required = true, description = "Unique client request key scoped to the customer (max 128 chars)")
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest request
    ) {
        OrderResponse response = orderService.createOrder(currentActor.requireActor(), idempotencyKey, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/{id}/status")
    @Operation(
            summary = "Transition order status",
            description = "Applies a legal transition under SELECT ... FOR UPDATE. Edges: PLACED→ACCEPTED (paid only, restaurant) | CANCELLED; ACCEPTED→READY (restaurant) | CANCELLED; READY→PICKED_UP (assigned rider) | CANCELLED (restaurant/admin only); PICKED_UP→DELIVERED (assigned rider). DELIVERED and CANCELLED are terminal."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Order transitioned"),
            @ApiResponse(responseCode = "400", description = "Invalid status or malformed JSON",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Authentication required",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "Role or ownership violation",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Order not found",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "INVALID_TRANSITION, PAYMENT_REQUIRED, or RIDER_NOT_ASSIGNED",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class),
                            examples = @ExampleObject(value = "{\"error\":{\"code\":\"PAYMENT_REQUIRED\",\"message\":\"Order must be paid before restaurant acceptance\",\"request_id\":\"req-123\"}}")))
    })
    public OrderResponse updateStatus(
            @PathVariable("id") UUID orderId,
            @Valid @RequestBody UpdateOrderStatusRequest request
    ) {
        return orderService.updateStatus(currentActor.requireActor(), orderId, request);
    }

    @GetMapping("/{id}")
    @Operation(
            summary = "Get order snapshot",
            description = "Returns the current authoritative order snapshot for the owning customer, owning restaurant, assigned rider, or admin. Inaccessible orders return 404 to avoid leaking existence."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Order snapshot"),
            @ApiResponse(responseCode = "401", description = "Authentication required",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Order not found or not accessible",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public OrderResponse getOrder(@PathVariable("id") UUID orderId) {
        return orderService.getOrder(currentActor.requireActor(), orderId);
    }

    @GetMapping
    @Operation(
            summary = "List orders (role-scoped, paginated)",
            description = "Lists orders visible to the authenticated actor with SQL filtering and bounded pagination (max size 100)."
    )
    public OrderPageResponse listOrders(
            @Parameter(description = "Zero-based page index") @RequestParam(name = "page", defaultValue = "0") int page,
            @Parameter(description = "Page size (1–100)") @RequestParam(name = "size", defaultValue = "20") int size,
            @Parameter(description = "Optional status filter (PLACED, ACCEPTED, READY, PICKED_UP, DELIVERED, CANCELLED)")
            @RequestParam(name = "status", required = false) String status
    ) {
        return orderService.listOrders(currentActor.requireActor(), page, size, status);
    }
}
