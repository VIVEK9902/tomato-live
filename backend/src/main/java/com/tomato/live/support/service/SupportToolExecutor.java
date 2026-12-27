package com.tomato.live.support.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.order.model.Order;
import com.tomato.live.support.service.OrderSupportSnapshotService.SupportSnapshot;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Explicit allowlisted read-only tool executor.
 * Rejects unknown tool names, unexpected argument keys, malformed JSON arguments,
 * and any order_id differing from the independently authorized request order.
 */
@Component
public class SupportToolExecutor {

    private final ObjectMapper objectMapper;

    public SupportToolExecutor(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public boolean isValidToolCall(String toolName, String rawArgumentsJson, UUID authorizedOrderId) {
        if (toolName == null || !SupportToolRegistry.ALLOWED_TOOLS.contains(toolName)) {
            return false;
        }
        String args = rawArgumentsJson == null ? "" : rawArgumentsJson.trim();
        if (args.isEmpty() || args.equals("{}")) {
            return true;
        }
        try {
            JsonNode node = objectMapper.readTree(args);
            if (!node.isObject()) {
                return false;
            }
            var fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                String key = entry.getKey();
                // Reject all unexpected arguments; if a provider ever sends order_id, it must match strictly.
                if ("order_id".equals(key)) {
                    JsonNode val = entry.getValue();
                    if (!val.isTextual() || !authorizedOrderId.toString().equals(val.asText())) {
                        return false;
                    }
                } else {
                    return false;
                }
            }
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    public Map<String, Object> execute(String toolName, SupportSnapshot snapshot) {
        if (!SupportToolRegistry.ALLOWED_TOOLS.contains(toolName)) {
            throw new IllegalArgumentException("Unsupported tool: " + toolName);
        }
        Order order = snapshot.order();
        return switch (toolName) {
            case SupportToolRegistry.TOOL_GET_ORDER_STATUS -> {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", order.status().name());
                out.put("payment_confirmed", order.isPaid());
                out.put("rider_assigned", order.assignedRiderId() != null);
                out.put("picked_up", order.pickedUpAt() != null);
                out.put("delivered", order.deliveredAt() != null);
                out.put("created_at", order.createdAt());
                out.put("paid_at", order.paidAt());
                out.put("accepted_at", order.acceptedAt());
                out.put("ready_at", order.readyAt());
                out.put("picked_up_at", order.pickedUpAt());
                out.put("delivered_at", order.deliveredAt());
                out.put("cancelled_at", order.cancelledAt());
                out.put("order_version", order.version());
                yield out;
            }
            case SupportToolRegistry.TOOL_GET_DELIVERY_ETA -> {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", order.status().name());
                out.put("rider_assigned", order.assignedRiderId() != null);
                out.put("rider_online", snapshot.riderLocation() == null ? null : snapshot.riderLocation().online());
                out.put("location_stale", snapshot.riderLocation() != null && !snapshot.riderLocation().online());
                out.put("location_store_unavailable", snapshot.storeUnavailable());
                out.put("eta_available", snapshot.eta().etaAvailable());
                out.put("eta_seconds", snapshot.eta().etaSeconds());
                out.put("estimated_delivery_at", snapshot.eta().estimatedDeliveryAt());
                out.put("eta_unavailable_reason", snapshot.eta().unavailableReason());
                yield out;
            }
            case SupportToolRegistry.TOOL_CLASSIFY_DELAY -> {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", order.status().name());
                out.put("delay_reason", snapshot.delay().reason().name());
                out.put("is_delayed", snapshot.delay().isDelayed());
                out.put("elapsed_seconds", snapshot.delay().elapsedSeconds());
                out.put("threshold_seconds", snapshot.delay().thresholdSeconds());
                out.put("evidence_summary", snapshot.delay().evidenceSummary());
                out.put("eta_available", snapshot.eta().etaAvailable());
                out.put("eta_seconds", snapshot.eta().etaSeconds());
                yield out;
            }
            default -> throw new IllegalArgumentException("Unsupported tool: " + toolName);
        };
    }
}
