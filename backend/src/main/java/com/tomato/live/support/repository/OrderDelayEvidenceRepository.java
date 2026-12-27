package com.tomato.live.support.repository;

import com.tomato.live.order.model.Order;
import com.tomato.live.order.model.OrderStatus;
import com.tomato.live.support.model.OrderDelayEvidence;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Read-only, batched SQL queries supplying dispatch/offer/assignment evidence
 * for deterministic delay classification without N+1 round trips.
 */
@Repository
public class OrderDelayEvidenceRepository {

    public record OrderWithEvidence(Order order, OrderDelayEvidence evidence) {
    }

    private static final String EVIDENCE_SELECT = """
            SELECT o.id, o.customer_id, o.restaurant_id, o.assigned_rider_id, o.status, o.total,
                   o.paid_at, o.pickup_latitude, o.pickup_longitude, o.delivery_latitude, o.delivery_longitude,
                   o.created_at, o.updated_at, o.accepted_at, o.ready_at, o.picked_up_at, o.delivered_at,
                   o.cancelled_at, o.cancellation_reason, o.version,
                   dj.status AS dj_status,
                   dj.last_error_code AS dj_last_error_code,
                   COALESCE(dj.attempt_count, 0) AS dj_attempt_count,
                   COALESCE(dj.dispatch_round, 0) AS dj_dispatch_round,
                   ra.assigned_at AS ra_assigned_at,
                   ra.released_at AS ra_released_at,
                   COALESCE(ro_agg.expired_count, 0) AS ro_expired_count,
                   COALESCE(ro_agg.has_pending, FALSE) AS ro_has_pending
            FROM orders o
            LEFT JOIN dispatch_jobs dj ON dj.order_id = o.id
            LEFT JOIN rider_assignments ra ON ra.order_id = o.id
            LEFT JOIN (
                SELECT order_id,
                       COUNT(*) FILTER (WHERE status = 'EXPIRED' OR (status = 'PENDING' AND expires_at <= clock_timestamp())) AS expired_count,
                       BOOL_OR(status = 'PENDING' AND expires_at > clock_timestamp()) AS has_pending
                FROM rider_offers
                GROUP BY order_id
            ) ro_agg ON ro_agg.order_id = o.id
            """;

    private static final RowMapper<OrderWithEvidence> ROW_MAPPER = (rs, rowNum) -> {
        Order order = new Order(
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
        OrderDelayEvidence evidence = new OrderDelayEvidence(
                rs.getString("dj_status"),
                rs.getString("dj_last_error_code"),
                rs.getInt("dj_attempt_count"),
                rs.getInt("dj_dispatch_round"),
                toInstant(rs, "ra_assigned_at"),
                toInstant(rs, "ra_released_at"),
                rs.getInt("ro_expired_count"),
                rs.getBoolean("ro_has_pending")
        );
        return new OrderWithEvidence(order, evidence);
    };

    private final JdbcTemplate jdbcTemplate;

    public OrderDelayEvidenceRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public OrderDelayEvidence findEvidenceForOrder(UUID orderId) {
        List<OrderWithEvidence> rows = jdbcTemplate.query(
                EVIDENCE_SELECT + " WHERE o.id = ?",
                ROW_MAPPER,
                orderId
        );
        return rows.isEmpty() ? OrderDelayEvidence.empty() : rows.getFirst().evidence();
    }

    public List<OrderWithEvidence> findActiveOrdersWithEvidence(OrderStatus statusFilter, int maxScan) {
        if (statusFilter != null) {
            return jdbcTemplate.query(
                    EVIDENCE_SELECT + " WHERE o.status = ? ORDER BY o.created_at ASC, o.id ASC LIMIT ?",
                    ROW_MAPPER,
                    statusFilter.name(),
                    maxScan
            );
        }
        return jdbcTemplate.query(
                EVIDENCE_SELECT + " WHERE o.status NOT IN ('DELIVERED', 'CANCELLED') ORDER BY o.created_at ASC, o.id ASC LIMIT ?",
                ROW_MAPPER,
                maxScan
        );
    }

    public long countActiveOrders(OrderStatus statusFilter) {
        Long count;
        if (statusFilter != null) {
            count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM orders WHERE status = ?",
                    Long.class,
                    statusFilter.name()
            );
        } else {
            count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM orders WHERE status NOT IN ('DELIVERED', 'CANCELLED')",
                    Long.class
            );
        }
        return count == null ? 0L : count;
    }

    private static Instant toInstant(ResultSet rs, String col) throws SQLException {
        Timestamp ts = rs.getTimestamp(col);
        return ts == null ? null : ts.toInstant();
    }
}
