package com.tomato.live.order.repository;

import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.order.model.Order;
import com.tomato.live.order.model.OrderStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class OrderRepository {

    public record IdempotencyRecord(
            UUID customerId,
            String idempotencyKey,
            String requestHash,
            UUID orderId,
            Integer responseStatus,
            String responseBodyJson
    ) {
    }

    private static final String BASE_SELECT = """
            SELECT id, customer_id, restaurant_id, assigned_rider_id, status, total,
                   paid_at, pickup_latitude, pickup_longitude, delivery_latitude, delivery_longitude,
                   created_at, updated_at, accepted_at, ready_at, picked_up_at, delivered_at,
                   cancelled_at, cancellation_reason, version
            FROM orders
            """;

    private static final RowMapper<Order> ORDER_ROW_MAPPER = (rs, rowNum) -> new Order(
            rs.getObject("id", UUID.class),
            rs.getObject("customer_id", UUID.class),
            rs.getObject("restaurant_id", UUID.class),
            rs.getObject("assigned_rider_id", UUID.class),
            OrderStatus.valueOf(rs.getString("status")),
            rs.getBigDecimal("total"),
            toInstant(rs, "paid_at"),
            rs.getDouble("pickup_latitude"),
            rs.getDouble("pickup_longitude"),
            rs.getDouble("delivery_latitude"),
            rs.getDouble("delivery_longitude"),
            toInstant(rs, "created_at"),
            toInstant(rs, "updated_at"),
            toInstant(rs, "accepted_at"),
            toInstant(rs, "ready_at"),
            toInstant(rs, "picked_up_at"),
            toInstant(rs, "delivered_at"),
            toInstant(rs, "cancelled_at"),
            rs.getString("cancellation_reason"),
            rs.getLong("version")
    );

    private final JdbcTemplate jdbcTemplate;

    public OrderRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Atomically reserves (customer_id, idempotency_key). Concurrent callers with the same
     * key wait on PostgreSQL's unique index until the first transaction commits or rolls back.
     */
    public int reserveIdempotencyKey(UUID customerId, String idempotencyKey, String requestHash) {
        return jdbcTemplate.update(
                """
                INSERT INTO order_idempotency (customer_id, idempotency_key, request_hash)
                VALUES (?, ?, ?)
                ON CONFLICT (customer_id, idempotency_key) DO NOTHING
                """,
                customerId,
                idempotencyKey,
                requestHash
        );
    }

    public Optional<IdempotencyRecord> findIdempotencyRecord(UUID customerId, String idempotencyKey) {
        List<IdempotencyRecord> results = jdbcTemplate.query(
                """
                SELECT customer_id, idempotency_key, request_hash, order_id, response_status, response_body::text AS response_body
                FROM order_idempotency
                WHERE customer_id = ? AND idempotency_key = ?
                """,
                (rs, rowNum) -> new IdempotencyRecord(
                        rs.getObject("customer_id", UUID.class),
                        rs.getString("idempotency_key"),
                        rs.getString("request_hash").trim(),
                        rs.getObject("order_id", UUID.class),
                        rs.getObject("response_status", Integer.class),
                        rs.getString("response_body")
                ),
                customerId,
                idempotencyKey
        );
        return results.stream().findFirst();
    }

    public void completeIdempotencyRecord(
            UUID customerId,
            String idempotencyKey,
            UUID orderId,
            int responseStatus,
            String responseBodyJson
    ) {
        jdbcTemplate.update(
                """
                UPDATE order_idempotency
                SET order_id = ?, response_status = ?, response_body = ?::jsonb
                WHERE customer_id = ? AND idempotency_key = ?
                """,
                orderId,
                responseStatus,
                responseBodyJson,
                customerId,
                idempotencyKey
        );
    }

    public Order insertOrder(
            UUID id,
            UUID customerId,
            UUID restaurantId,
            BigDecimal total,
            double pickupLat,
            double pickupLng,
            double deliveryLat,
            double deliveryLng
    ) {
        return jdbcTemplate.queryForObject(
                """
                INSERT INTO orders (
                    id, customer_id, restaurant_id, status, total,
                    pickup_latitude, pickup_longitude, delivery_latitude, delivery_longitude,
                    version
                )
                VALUES (?, ?, ?, 'PLACED', ?, ?, ?, ?, ?, 1)
                RETURNING id, customer_id, restaurant_id, assigned_rider_id, status, total,
                          paid_at, pickup_latitude, pickup_longitude, delivery_latitude, delivery_longitude,
                          created_at, updated_at, accepted_at, ready_at, picked_up_at, delivered_at,
                          cancelled_at, cancellation_reason, version
                """,
                ORDER_ROW_MAPPER,
                id,
                customerId,
                restaurantId,
                total,
                pickupLat,
                pickupLng,
                deliveryLat,
                deliveryLng
        );
    }

    public void insertStatusHistory(
            UUID orderId,
            OrderStatus previousStatus,
            OrderStatus newStatus,
            UUID changedByActorId,
            String reason,
            long orderVersion
    ) {
        jdbcTemplate.update(
                """
                INSERT INTO order_status_history (
                    id, order_id, previous_status, new_status, changed_by_actor_id, reason, order_version
                )
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                UUID.randomUUID(),
                orderId,
                previousStatus == null ? null : previousStatus.name(),
                newStatus.name(),
                changedByActorId,
                reason,
                orderVersion
        );
    }

    public Optional<Order> findById(UUID orderId) {
        List<Order> results = jdbcTemplate.query(
                BASE_SELECT + " WHERE id = ?",
                ORDER_ROW_MAPPER,
                orderId
        );
        return results.stream().findFirst();
    }

    public Optional<Order> findByIdForUpdate(UUID orderId) {
        List<Order> results = jdbcTemplate.query(
                BASE_SELECT + " WHERE id = ? FOR UPDATE",
                ORDER_ROW_MAPPER,
                orderId
        );
        return results.stream().findFirst();
    }

    public Order updateStatus(
            UUID orderId,
            OrderStatus targetStatus,
            String cancellationReason
    ) {
        String timestampColumn = switch (targetStatus) {
            case ACCEPTED -> "accepted_at = CURRENT_TIMESTAMP, ";
            case READY -> "ready_at = CURRENT_TIMESTAMP, ";
            case PICKED_UP -> "picked_up_at = CURRENT_TIMESTAMP, ";
            case DELIVERED -> "delivered_at = CURRENT_TIMESTAMP, ";
            case CANCELLED -> "cancelled_at = CURRENT_TIMESTAMP, cancellation_reason = ?, ";
            case PLACED -> throw new IllegalArgumentException("Cannot transition to PLACED");
        };

        String sql = "UPDATE orders SET status = ?, " + timestampColumn
                + "updated_at = CURRENT_TIMESTAMP, version = version + 1 "
                + "WHERE id = ? "
                + "RETURNING id, customer_id, restaurant_id, assigned_rider_id, status, total, "
                + "paid_at, pickup_latitude, pickup_longitude, delivery_latitude, delivery_longitude, "
                + "created_at, updated_at, accepted_at, ready_at, picked_up_at, delivered_at, "
                + "cancelled_at, cancellation_reason, version";

        if (targetStatus == OrderStatus.CANCELLED) {
            return jdbcTemplate.queryForObject(
                    sql,
                    ORDER_ROW_MAPPER,
                    targetStatus.name(),
                    cancellationReason,
                    orderId
            );
        }
        return jdbcTemplate.queryForObject(
                sql,
                ORDER_ROW_MAPPER,
                targetStatus.name(),
                orderId
        );
    }

    /**
     * Atomically assigns a rider only while the order is READY and unassigned.
     * Leaves status as READY until explicit pickup.
     */
    public int assignRiderAtomically(UUID orderId, UUID riderId) {
        return jdbcTemplate.update(
                """
                UPDATE orders
                SET assigned_rider_id = ?,
                    updated_at = CURRENT_TIMESTAMP,
                    version = version + 1
                WHERE id = ?
                  AND status = 'READY'
                  AND assigned_rider_id IS NULL
                """,
                riderId,
                orderId
        );
    }

    public List<Order> findPage(
            ActorRole role,
            UUID actorId,
            OrderStatus statusFilter,
            int limit,
            int offset
    ) {
        StringBuilder sql = new StringBuilder(BASE_SELECT);
        List<Object> params = new ArrayList<>();
        appendScopeWhere(sql, params, role, actorId, statusFilter);
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?");
        params.add(limit);
        params.add(offset);
        return jdbcTemplate.query(sql.toString(), ORDER_ROW_MAPPER, params.toArray());
    }

    public long countScoped(ActorRole role, UUID actorId, OrderStatus statusFilter) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM orders");
        List<Object> params = new ArrayList<>();
        appendScopeWhere(sql, params, role, actorId, statusFilter);
        Long count = jdbcTemplate.queryForObject(sql.toString(), Long.class, params.toArray());
        return count == null ? 0L : count;
    }

    private void appendScopeWhere(
            StringBuilder sql,
            List<Object> params,
            ActorRole role,
            UUID actorId,
            OrderStatus statusFilter
    ) {
        List<String> clauses = new ArrayList<>();
        switch (role) {
            case CUSTOMER -> {
                clauses.add("customer_id = ?");
                params.add(actorId);
            }
            case RESTAURANT -> {
                clauses.add("restaurant_id = ?");
                params.add(actorId);
            }
            case RIDER -> {
                clauses.add("assigned_rider_id = ?");
                params.add(actorId);
            }
            case ADMIN -> {
                // Admin sees all orders.
            }
        }
        if (statusFilter != null) {
            clauses.add("status = ?");
            params.add(statusFilter.name());
        }
        if (!clauses.isEmpty()) {
            sql.append(" WHERE ").append(String.join(" AND ", clauses));
        }
    }

    private static Instant toInstant(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }
}
