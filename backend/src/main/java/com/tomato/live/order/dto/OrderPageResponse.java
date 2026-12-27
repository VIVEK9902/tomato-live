package com.tomato.live.order.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

@Schema(name = "OrderPageResponse", description = "Paginated role-scoped order list.")
public record OrderPageResponse(
        List<OrderResponse> orders,
        int page,
        int size,
        long total_elements,
        int total_pages
) {
}
