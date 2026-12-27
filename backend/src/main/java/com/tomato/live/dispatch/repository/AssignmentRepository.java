package com.tomato.live.dispatch.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public class AssignmentRepository {

    private final JdbcTemplate jdbcTemplate;

    public AssignmentRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public int insertAssignment(UUID orderId, UUID riderId, UUID offerId) {
        return jdbcTemplate.update(
                """
                INSERT INTO rider_assignments (order_id, rider_id, offer_id, assigned_at)
                VALUES (?, ?, ?, clock_timestamp())
                """,
                orderId,
                riderId,
                offerId
        );
    }

    public boolean hasActiveAssignment(UUID orderId, UUID riderId) {
        Integer count = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM rider_assignments
                WHERE order_id = ? AND rider_id = ? AND released_at IS NULL
                """,
                Integer.class,
                orderId,
                riderId
        );
        return count != null && count > 0;
    }

    /**
     * Releases an active assignment exactly once.
     */
    public int releaseActiveAssignment(UUID orderId, String reason) {
        return jdbcTemplate.update(
                """
                UPDATE rider_assignments
                SET released_at = clock_timestamp(),
                    release_reason = ?
                WHERE order_id = ?
                  AND released_at IS NULL
                """,
                reason,
                orderId
        );
    }
}
