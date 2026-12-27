package com.tomato.live.dispatch.repository;

import com.tomato.live.dispatch.model.OfferStatus;
import com.tomato.live.dispatch.model.RiderOffer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Repository
public class OfferRepository {

    public record RiderCapacitySnapshot(UUID riderId, int capacity, boolean active, int activeAssignments, int pendingReservations) {
        public boolean hasAvailableSlot() {
            return active && (activeAssignments + pendingReservations) < capacity;
        }
    }

    private static final String BASE_SELECT = """
            SELECT id, order_id, rider_id, status, dispatch_round, offered_at, expires_at,
                   accepted_at, expired_at, cancelled_at, distance_meters
            FROM rider_offers
            """;

    private static final RowMapper<RiderOffer> ROW_MAPPER = (rs, rowNum) -> new RiderOffer(
            rs.getObject("id", UUID.class),
            rs.getObject("order_id", UUID.class),
            rs.getObject("rider_id", UUID.class),
            OfferStatus.valueOf(rs.getString("status")),
            rs.getInt("dispatch_round"),
            toInstant(rs, "offered_at"),
            toInstant(rs, "expires_at"),
            toInstant(rs, "accepted_at"),
            toInstant(rs, "expired_at"),
            toInstant(rs, "cancelled_at"),
            (Double) rs.getObject("distance_meters")
    );

    private final JdbcTemplate jdbcTemplate;

    public OfferRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public RiderOffer createPendingOffer(
            UUID orderId,
            UUID riderId,
            int dispatchRound,
            int ttlSeconds,
            double distanceMeters
    ) {
        UUID id = UUID.randomUUID();
        return jdbcTemplate.queryForObject(
                """
                INSERT INTO rider_offers (
                    id, order_id, rider_id, status, dispatch_round,
                    offered_at, expires_at, distance_meters
                )
                SELECT ?, ?, ?, 'PENDING', ?,
                       ts.now_ts,
                       ts.now_ts + make_interval(secs => ?),
                       ?
                FROM (SELECT clock_timestamp() AS now_ts) ts
                RETURNING id, order_id, rider_id, status, dispatch_round, offered_at, expires_at,
                          accepted_at, expired_at, cancelled_at, distance_meters
                """,
                ROW_MAPPER,
                id,
                orderId,
                riderId,
                dispatchRound,
                ttlSeconds,
                distanceMeters
        );
    }

    public Optional<RiderOffer> findById(UUID offerId) {
        List<RiderOffer> results = jdbcTemplate.query(BASE_SELECT + " WHERE id = ?", ROW_MAPPER, offerId);
        return results.stream().findFirst();
    }

    public Optional<RiderOffer> findByIdForUpdate(UUID offerId) {
        List<RiderOffer> results = jdbcTemplate.query(BASE_SELECT + " WHERE id = ? FOR UPDATE", ROW_MAPPER, offerId);
        return results.stream().findFirst();
    }

    public Optional<RiderOffer> findPendingOfferForOrder(UUID orderId) {
        List<RiderOffer> results = jdbcTemplate.query(
                BASE_SELECT + " WHERE order_id = ? AND status = 'PENDING'",
                ROW_MAPPER,
                orderId
        );
        return results.stream().findFirst();
    }

    public Optional<RiderOffer> findPendingOfferForOrderForUpdate(UUID orderId) {
        List<RiderOffer> results = jdbcTemplate.query(
                BASE_SELECT + " WHERE order_id = ? AND status = 'PENDING' FOR UPDATE",
                ROW_MAPPER,
                orderId
        );
        return results.stream().findFirst();
    }

    /**
     * Returns only live, unexpired PENDING offers belonging to the rider for READY unassigned orders.
     */
    public List<RiderOffer> findActiveOffersForRider(UUID riderId) {
        return jdbcTemplate.query(
                """
                SELECT ro.id, ro.order_id, ro.rider_id, ro.status, ro.dispatch_round,
                       ro.offered_at, ro.expires_at, ro.accepted_at, ro.expired_at,
                       ro.cancelled_at, ro.distance_meters
                FROM rider_offers ro
                JOIN orders o ON o.id = ro.order_id
                WHERE ro.rider_id = ?
                  AND ro.status = 'PENDING'
                  AND ro.expires_at > clock_timestamp()
                  AND o.status = 'READY'
                  AND o.assigned_rider_id IS NULL
                ORDER BY ro.offered_at ASC, ro.id ASC
                """,
                ROW_MAPPER,
                riderId
        );
    }

    public Set<UUID> findAttemptedRidersInRound(UUID orderId, int dispatchRound) {
        List<UUID> ids = jdbcTemplate.queryForList(
                """
                SELECT DISTINCT rider_id
                FROM rider_offers
                WHERE order_id = ? AND dispatch_round = ?
                """,
                UUID.class,
                orderId,
                dispatchRound
        );
        return new HashSet<>(ids);
    }

    public int expirePendingOfferIfPastDeadline(UUID offerId) {
        return jdbcTemplate.update(
                """
                UPDATE rider_offers
                SET status = 'EXPIRED',
                    expired_at = clock_timestamp()
                WHERE id = ?
                  AND status = 'PENDING'
                  AND expires_at <= clock_timestamp()
                """,
                offerId
        );
    }

    public int expireOfferById(UUID offerId) {
        return jdbcTemplate.update(
                """
                UPDATE rider_offers
                SET status = 'EXPIRED',
                    expired_at = clock_timestamp()
                WHERE id = ?
                  AND status = 'PENDING'
                """,
                offerId
        );
    }

    public int cancelPendingOffersForOrder(UUID orderId) {
        return jdbcTemplate.update(
                """
                UPDATE rider_offers
                SET status = 'CANCELLED',
                    cancelled_at = clock_timestamp()
                WHERE order_id = ?
                  AND status = 'PENDING'
                """,
                orderId
        );
    }

    /**
     * Authoritative atomic offer acceptance evaluated using clock_timestamp() AFTER lock acquisition.
     */
    public Optional<RiderOffer> acceptPendingOfferAtomically(UUID offerId, UUID riderId) {
        List<RiderOffer> updated = jdbcTemplate.query(
                """
                UPDATE rider_offers
                SET status = 'ACCEPTED',
                    accepted_at = clock_timestamp()
                WHERE id = ?
                  AND rider_id = ?
                  AND status = 'PENDING'
                  AND expires_at > clock_timestamp()
                RETURNING id, order_id, rider_id, status, dispatch_round, offered_at, expires_at,
                          accepted_at, expired_at, cancelled_at, distance_meters
                """,
                ROW_MAPPER,
                offerId,
                riderId
        );
        return updated.stream().findFirst();
    }

    /**
     * Locks the rider_profiles row so all load-changing operations serialize on the rider.
     */
    public Optional<Integer> lockRiderCapacity(UUID riderId) {
        List<Integer> results = jdbcTemplate.query(
                """
                SELECT rp.capacity
                FROM rider_profiles rp
                JOIN actors a ON a.id = rp.actor_id
                WHERE rp.actor_id = ? AND a.is_active = TRUE
                FOR UPDATE OF rp
                """,
                (rs, rowNum) -> rs.getInt("capacity"),
                riderId
        );
        return results.stream().findFirst();
    }

    /**
     * Fresh canonical load calculation executed AFTER locking rider_profiles.
     * Excludes excludeOfferId when converting a pending reservation into an active assignment.
     */
    public int calculateRiderLoad(UUID riderId, UUID excludeOfferId) {
        Integer activeAssignments = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM rider_assignments WHERE rider_id = ? AND released_at IS NULL",
                Integer.class,
                riderId
        );
        Integer pendingOffers;
        if (excludeOfferId == null) {
            pendingOffers = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM rider_offers
                    WHERE rider_id = ?
                      AND status = 'PENDING'
                      AND expires_at > clock_timestamp()
                    """,
                    Integer.class,
                    riderId
            );
        } else {
            pendingOffers = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM rider_offers
                    WHERE rider_id = ?
                      AND status = 'PENDING'
                      AND expires_at > clock_timestamp()
                      AND id <> ?
                    """,
                    Integer.class,
                    riderId,
                    excludeOfferId
            );
        }
        return (activeAssignments == null ? 0 : activeAssignments)
                + (pendingOffers == null ? 0 : pendingOffers);
    }

    /**
     * Batched availability pre-filter (zero N+1 queries) used before per-candidate locked reservation.
     */
    public Map<UUID, RiderCapacitySnapshot> findRiderCapacitiesBatch(List<UUID> riderIds) {
        if (riderIds.isEmpty()) {
            return Map.of();
        }
        UUID[] idArray = riderIds.toArray(UUID[]::new);
        Map<UUID, RiderCapacitySnapshot> result = new HashMap<>();
        jdbcTemplate.query(
                con -> {
                    var sqlArray = con.createArrayOf("uuid", idArray);
                    var ps = con.prepareStatement("""
                            SELECT rp.actor_id,
                                   rp.capacity,
                                   a.is_active,
                                   COALESCE(aa.cnt, 0) AS active_assignments,
                                   COALESCE(po.cnt, 0) AS pending_reservations
                            FROM rider_profiles rp
                            JOIN actors a ON a.id = rp.actor_id
                            LEFT JOIN (
                                SELECT rider_id, COUNT(*) AS cnt
                                FROM rider_assignments
                                WHERE released_at IS NULL AND rider_id = ANY (?)
                                GROUP BY rider_id
                            ) aa ON aa.rider_id = rp.actor_id
                            LEFT JOIN (
                                SELECT rider_id, COUNT(*) AS cnt
                                FROM rider_offers
                                WHERE status = 'PENDING' AND expires_at > clock_timestamp() AND rider_id = ANY (?)
                                GROUP BY rider_id
                            ) po ON po.rider_id = rp.actor_id
                            WHERE rp.actor_id = ANY (?)
                            """);
                    ps.setArray(1, sqlArray);
                    ps.setArray(2, sqlArray);
                    ps.setArray(3, sqlArray);
                    return ps;
                },
                rs -> {
                    UUID id = rs.getObject("actor_id", UUID.class);
                    result.put(id, new RiderCapacitySnapshot(
                            id,
                            rs.getInt("capacity"),
                            rs.getBoolean("is_active"),
                            rs.getInt("active_assignments"),
                            rs.getInt("pending_reservations")
                    ));
                }
        );
        return result;
    }

    private static Instant toInstant(ResultSet rs, String col) throws SQLException {
        Timestamp ts = rs.getTimestamp(col);
        return ts == null ? null : ts.toInstant();
    }
}
