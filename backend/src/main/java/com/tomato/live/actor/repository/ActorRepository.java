package com.tomato.live.actor.repository;

import com.tomato.live.actor.model.Actor;
import com.tomato.live.actor.model.ActorDetails;
import com.tomato.live.actor.model.ActorRole;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class ActorRepository {

    public record NewActorRow(UUID id, ActorRole role, String displayName) {
    }

    public record NewCustomerProfileRow(UUID actorId, BigDecimal defaultLatitude, BigDecimal defaultLongitude) {
    }

    public record NewRestaurantProfileRow(
            UUID actorId,
            String restaurantName,
            BigDecimal latitude,
            BigDecimal longitude
    ) {
    }

    public record NewRiderProfileRow(UUID actorId, int capacity) {
    }

    public record GeoPoint(double lat, double lng) {
    }

    private static final int BATCH_SIZE = 200;

    private static final RowMapper<Actor> ACTOR_ROW_MAPPER = (rs, rowNum) -> {
        Timestamp createdAt = rs.getTimestamp("created_at");
        Timestamp updatedAt = rs.getTimestamp("updated_at");
        return new Actor(
                rs.getObject("id", UUID.class),
                ActorRole.valueOf(rs.getString("role")),
                rs.getString("display_name"),
                rs.getBoolean("is_active"),
                createdAt.toInstant(),
                updatedAt.toInstant()
        );
    };

    private static final RowMapper<ActorDetails> ACTOR_DETAILS_ROW_MAPPER = (rs, rowNum) -> {
        Integer capacity = rs.getObject("capacity", Integer.class);
        return new ActorDetails(
                rs.getObject("id", UUID.class),
                ActorRole.valueOf(rs.getString("role")),
                rs.getString("display_name"),
                rs.getBoolean("is_active"),
                capacity
        );
    };

    private final JdbcTemplate jdbcTemplate;

    public ActorRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void batchInsertActors(List<NewActorRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        jdbcTemplate.batchUpdate(
                """
                INSERT INTO actors (id, role, display_name, is_active)
                VALUES (?, ?, ?, TRUE)
                """,
                rows,
                BATCH_SIZE,
                (ps, row) -> {
                    ps.setObject(1, row.id());
                    ps.setString(2, row.role().name());
                    ps.setString(3, row.displayName());
                }
        );
    }

    public void batchInsertCustomerProfiles(List<NewCustomerProfileRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        jdbcTemplate.batchUpdate(
                """
                INSERT INTO customer_profiles (actor_id, role, default_latitude, default_longitude)
                VALUES (?, 'CUSTOMER', ?, ?)
                """,
                rows,
                BATCH_SIZE,
                (ps, row) -> {
                    ps.setObject(1, row.actorId());
                    ps.setBigDecimal(2, row.defaultLatitude());
                    ps.setBigDecimal(3, row.defaultLongitude());
                }
        );
    }

    public void batchInsertRestaurantProfiles(List<NewRestaurantProfileRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        jdbcTemplate.batchUpdate(
                """
                INSERT INTO restaurant_profiles (actor_id, role, restaurant_name, latitude, longitude)
                VALUES (?, 'RESTAURANT', ?, ?, ?)
                """,
                rows,
                BATCH_SIZE,
                (ps, row) -> {
                    ps.setObject(1, row.actorId());
                    ps.setString(2, row.restaurantName());
                    ps.setBigDecimal(3, row.latitude());
                    ps.setBigDecimal(4, row.longitude());
                }
        );
    }

    public void batchInsertRiderProfiles(List<NewRiderProfileRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        jdbcTemplate.batchUpdate(
                """
                INSERT INTO rider_profiles (actor_id, role, capacity)
                VALUES (?, 'RIDER', ?)
                """,
                rows,
                BATCH_SIZE,
                (ps, row) -> {
                    ps.setObject(1, row.actorId());
                    ps.setInt(2, row.capacity());
                }
        );
    }

    public void insertAdminActor(UUID id, String displayName) {
        jdbcTemplate.update(
                """
                INSERT INTO actors (id, role, display_name, is_active)
                VALUES (?, 'ADMIN', ?, TRUE)
                """,
                id,
                displayName
        );
    }

    public Optional<Actor> findById(UUID id) {
        List<Actor> results = jdbcTemplate.query(
                """
                SELECT id, role, display_name, is_active, created_at, updated_at
                FROM actors
                WHERE id = ?
                """,
                ACTOR_ROW_MAPPER,
                id
        );
        return results.stream().findFirst();
    }

    public Optional<ActorDetails> findDetailsById(UUID id) {
        List<ActorDetails> results = jdbcTemplate.query(
                """
                SELECT a.id, a.role, a.display_name, a.is_active, rp.capacity
                FROM actors a
                LEFT JOIN rider_profiles rp ON rp.actor_id = a.id
                WHERE a.id = ?
                """,
                ACTOR_DETAILS_ROW_MAPPER,
                id
        );
        return results.stream().findFirst();
    }

    public int setActive(UUID id, boolean active) {
        return jdbcTemplate.update(
                """
                UPDATE actors
                SET is_active = ?, updated_at = CURRENT_TIMESTAMP
                WHERE id = ?
                """,
                active,
                id
        );
    }

    public java.util.Set<UUID> findActiveActorIds(java.util.Collection<UUID> ids) {
        if (ids == null || ids.isEmpty()) {
            return java.util.Set.of();
        }
        UUID[] idArray = ids.stream().distinct().toArray(UUID[]::new);
        java.util.Set<UUID> active = new java.util.HashSet<>();
        jdbcTemplate.query(
                con -> {
                    var sqlArray = con.createArrayOf("uuid", idArray);
                    var ps = con.prepareStatement("SELECT id FROM actors WHERE id = ANY (?) AND is_active = TRUE");
                    ps.setArray(1, sqlArray);
                    return ps;
                },
                rs -> {
                    active.add(rs.getObject("id", UUID.class));
                }
        );
        return active;
    }

    public Optional<GeoPoint> findCustomerDefaultLocation(UUID customerId) {
        List<GeoPoint> results = jdbcTemplate.query(
                """
                SELECT cp.default_latitude, cp.default_longitude
                FROM customer_profiles cp
                JOIN actors a ON a.id = cp.actor_id
                WHERE cp.actor_id = ? AND a.is_active = TRUE
                """,
                (rs, rowNum) -> new GeoPoint(
                        rs.getBigDecimal("default_latitude").doubleValue(),
                        rs.getBigDecimal("default_longitude").doubleValue()
                ),
                customerId
        );
        return results.stream().findFirst();
    }

    public Optional<GeoPoint> findActiveRestaurantLocation(UUID restaurantId) {
        List<GeoPoint> results = jdbcTemplate.query(
                """
                SELECT rp.latitude, rp.longitude
                FROM restaurant_profiles rp
                JOIN actors a ON a.id = rp.actor_id
                WHERE rp.actor_id = ? AND a.is_active = TRUE
                """,
                (rs, rowNum) -> new GeoPoint(
                        rs.getBigDecimal("latitude").doubleValue(),
                        rs.getBigDecimal("longitude").doubleValue()
                ),
                restaurantId
        );
        return results.stream().findFirst();
    }
}
