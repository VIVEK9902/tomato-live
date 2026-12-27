package com.tomato.live.rider.store;

import com.tomato.live.common.error.ApiException;
import com.tomato.live.common.validation.GeoValidation;
import com.tomato.live.rider.config.RiderLocationProperties;
import com.tomato.live.rider.model.NearbyRider;
import com.tomato.live.rider.model.RiderLocationSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoLocation;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoSearchCommandArgs;
import org.springframework.data.redis.connection.ReturnType;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Redis GEO-backed ephemeral rider location store.
 * Keys:
 *   - tomato:riders:geo            GEO index (member = rider UUID, longitude FIRST)
 *   - tomato:riders:last_seen      ZSET (member = rider UUID, score = Redis TIME epoch ms)
 *   - tomato:rider:{id}:location   Hash (lat, lng, updated_at_ms) with bounded TTL
 */
@Repository
public class RedisRiderLocationStore implements RiderLocationStore {

    public static final String GEO_KEY = "tomato:riders:geo";
    public static final String LAST_SEEN_KEY = "tomato:riders:last_seen";
    private static final String SNAPSHOT_KEY_PREFIX = "tomato:rider:";
    private static final String SNAPSHOT_KEY_SUFFIX = ":location";
    private static final int MAX_SEARCH_COUNT = 1000;

    private static final Logger log = LoggerFactory.getLogger(RedisRiderLocationStore.class);

    private final StringRedisTemplate redisTemplate;
    private final DefaultRedisScript<Long> updateRiderLocationScript;
    private final DefaultRedisScript<Long> cleanupStaleRiderScript;
    private final RiderLocationProperties properties;
    private final byte[] updateScriptBytes;

    public RedisRiderLocationStore(
            StringRedisTemplate redisTemplate,
            DefaultRedisScript<Long> updateRiderLocationScript,
            DefaultRedisScript<Long> cleanupStaleRiderScript,
            RiderLocationProperties properties
    ) {
        this.redisTemplate = redisTemplate;
        this.updateRiderLocationScript = updateRiderLocationScript;
        this.cleanupStaleRiderScript = cleanupStaleRiderScript;
        this.properties = properties;
        this.updateScriptBytes = updateRiderLocationScript.getScriptAsString().getBytes(StandardCharsets.UTF_8);
    }

    public static String snapshotKey(UUID riderId) {
        return SNAPSHOT_KEY_PREFIX + riderId + SNAPSHOT_KEY_SUFFIX;
    }

    @Override
    public RiderLocationSnapshot updateLocation(UUID riderId, double lat, double lng) {
        GeoValidation.requireValidRedisGeoCoordinates(lat, lng);
        String riderMember = riderId.toString();
        String lngStr = plainDouble(lng);
        String latStr = plainDouble(lat);
        String ttlStr = Long.toString(properties.snapshotTtlSeconds());
        try {
            Long updatedAtMs = redisTemplate.execute(
                    updateRiderLocationScript,
                    List.of(GEO_KEY, LAST_SEEN_KEY, snapshotKey(riderId)),
                    riderMember,
                    lngStr,
                    latStr,
                    ttlStr
            );
            if (updatedAtMs == null) {
                throw unavailable();
            }
            return new RiderLocationSnapshot(riderId, lat, lng, Instant.ofEpochMilli(updatedAtMs), true);
        } catch (DataAccessException ex) {
            log.warn("Redis location update failed: {}", ex.getClass().getSimpleName());
            throw unavailable();
        }
    }

    @Override
    public void seedLocations(List<RiderSeedLocation> locations) {
        if (locations.isEmpty()) {
            return;
        }
        for (RiderSeedLocation loc : locations) {
            GeoValidation.requireValidRedisGeoCoordinates(loc.lat(), loc.lng());
        }
        byte[] geoKeyBytes = GEO_KEY.getBytes(StandardCharsets.UTF_8);
        byte[] lastSeenKeyBytes = LAST_SEEN_KEY.getBytes(StandardCharsets.UTF_8);
        byte[] ttlBytes = Long.toString(properties.snapshotTtlSeconds()).getBytes(StandardCharsets.UTF_8);

        try {
            List<Object> results = redisTemplate.executePipelined((RedisCallback<Object>) connection -> {
                for (RiderSeedLocation loc : locations) {
                    byte[] riderBytes = loc.riderId().toString().getBytes(StandardCharsets.UTF_8);
                    byte[] snapBytes = snapshotKey(loc.riderId()).getBytes(StandardCharsets.UTF_8);
                    byte[] lngBytes = plainDouble(loc.lng()).getBytes(StandardCharsets.UTF_8);
                    byte[] latBytes = plainDouble(loc.lat()).getBytes(StandardCharsets.UTF_8);
                    connection.scriptingCommands().eval(
                            updateScriptBytes,
                            ReturnType.INTEGER,
                            3,
                            geoKeyBytes,
                            lastSeenKeyBytes,
                            snapBytes,
                            riderBytes,
                            lngBytes,
                            latBytes,
                            ttlBytes
                    );
                }
                return null;
            });
            if (results.size() != locations.size()) {
                throw unavailable();
            }
            for (Object item : results) {
                if (!(item instanceof Number)) {
                    throw unavailable();
                }
            }
        } catch (ApiException ex) {
            bestEffortCleanup(locations.stream().map(RiderSeedLocation::riderId).toList());
            throw ex;
        } catch (DataAccessException ex) {
            log.warn("Redis eval rider seeding failed: {}", ex.getClass().getSimpleName());
            bestEffortCleanup(locations.stream().map(RiderSeedLocation::riderId).toList());
            throw unavailable();
        }
    }

    @Override
    public void removeLocations(Collection<UUID> riderIds) {
        if (riderIds.isEmpty()) {
            return;
        }
        try {
            Object[] members = riderIds.stream().map(UUID::toString).toArray();
            List<String> snapshotKeys = riderIds.stream().map(RedisRiderLocationStore::snapshotKey).toList();
            redisTemplate.opsForGeo().remove(GEO_KEY, riderIds.stream().map(UUID::toString).toArray(String[]::new));
            redisTemplate.opsForZSet().remove(LAST_SEEN_KEY, members);
            redisTemplate.delete(snapshotKeys);
        } catch (DataAccessException ex) {
            log.warn("Redis rider location cleanup failed: {}", ex.getClass().getSimpleName());
        }
    }

    @Override
    public Optional<RiderLocationSnapshot> getLatestRiderLocation(UUID riderId) {
        try {
            Long nowMs = currentRedisTimeMs();
            String riderMember = riderId.toString();
            String snapKey = snapshotKey(riderId);
            List<Object> pipe = redisTemplate.executePipelined((RedisCallback<Object>) connection -> {
                byte[] snapBytes = snapKey.getBytes(StandardCharsets.UTF_8);
                byte[] lastSeenBytes = LAST_SEEN_KEY.getBytes(StandardCharsets.UTF_8);
                byte[] riderBytes = riderMember.getBytes(StandardCharsets.UTF_8);
                connection.hashCommands().hMGet(
                        snapBytes,
                        "lat".getBytes(StandardCharsets.UTF_8),
                        "lng".getBytes(StandardCharsets.UTF_8),
                        "updated_at_ms".getBytes(StandardCharsets.UTF_8)
                );
                connection.zSetCommands().zScore(lastSeenBytes, riderBytes);
                return null;
            });

            if (pipe.size() < 2) {
                return Optional.empty();
            }
            @SuppressWarnings("unchecked")
            List<String> hashValues = (List<String>) pipe.get(0);
            Double score = (Double) pipe.get(1);
            if (hashValues == null || hashValues.size() < 3
                    || hashValues.get(0) == null || hashValues.get(1) == null || score == null) {
                return Optional.empty();
            }
            double lat = Double.parseDouble(hashValues.get(0));
            double lng = Double.parseDouble(hashValues.get(1));
            long lastSeenMs = score.longValue();
            boolean online = (nowMs - lastSeenMs) < properties.offlineThresholdMillis();
            return Optional.of(new RiderLocationSnapshot(
                    riderId,
                    lat,
                    lng,
                    Instant.ofEpochMilli(lastSeenMs),
                    online
            ));
        } catch (DataAccessException ex) {
            log.warn("Redis getLatestRiderLocation failed: {}", ex.getClass().getSimpleName());
            throw unavailable();
        }
    }

    @Override
    public Map<UUID, RiderLocationSnapshot> getLatestRiderLocations(Collection<UUID> riderIds) {
        if (riderIds == null || riderIds.isEmpty()) {
            return Map.of();
        }
        List<UUID> uniqueIds = riderIds.stream().distinct().toList();
        try {
            Long nowMs = currentRedisTimeMs();
            byte[] lastSeenKeyBytes = LAST_SEEN_KEY.getBytes(StandardCharsets.UTF_8);
            byte[] latField = "lat".getBytes(StandardCharsets.UTF_8);
            byte[] lngField = "lng".getBytes(StandardCharsets.UTF_8);
            byte[] tsField = "updated_at_ms".getBytes(StandardCharsets.UTF_8);

            List<Object> pipe = redisTemplate.executePipelined((RedisCallback<Object>) connection -> {
                for (UUID riderId : uniqueIds) {
                    byte[] snapBytes = snapshotKey(riderId).getBytes(StandardCharsets.UTF_8);
                    byte[] riderBytes = riderId.toString().getBytes(StandardCharsets.UTF_8);
                    connection.hashCommands().hMGet(snapBytes, latField, lngField, tsField);
                    connection.zSetCommands().zScore(lastSeenKeyBytes, riderBytes);
                }
                return null;
            });

            long thresholdMs = properties.offlineThresholdMillis();
            Map<UUID, RiderLocationSnapshot> result = new HashMap<>();
            for (int i = 0; i < uniqueIds.size() && (i * 2 + 1) < pipe.size(); i++) {
                @SuppressWarnings("unchecked")
                List<String> hashValues = (List<String>) pipe.get(i * 2);
                Double score = (Double) pipe.get(i * 2 + 1);
                if (hashValues == null || hashValues.size() < 3
                        || hashValues.get(0) == null || hashValues.get(1) == null || score == null) {
                    continue;
                }
                double lat = Double.parseDouble(hashValues.get(0));
                double lng = Double.parseDouble(hashValues.get(1));
                long lastSeenMs = score.longValue();
                boolean online = (nowMs - lastSeenMs) < thresholdMs;
                UUID riderId = uniqueIds.get(i);
                result.put(riderId, new RiderLocationSnapshot(
                        riderId, lat, lng, Instant.ofEpochMilli(lastSeenMs), online
                ));
            }
            return result;
        } catch (DataAccessException ex) {
            log.warn("Redis batched getLatestRiderLocations failed: {}", ex.getClass().getSimpleName());
            throw unavailable();
        }
    }

    @Override
    public List<NearbyRider> findNearbyOnlineRiders(double lat, double lng, double radiusKm, int limit) {
        GeoValidation.requireValidRedisGeoCoordinates(lat, lng);
        if (!Double.isFinite(radiusKm) || radiusKm <= 0.0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_LOCATION", "Search radius must be positive");
        }
        if (limit <= 0) {
            return List.of();
        }

        try {
            Long nowMs = currentRedisTimeMs();
            long thresholdMs = properties.offlineThresholdMillis();
            int searchCount = Math.min(Math.max(limit * 4, 25), MAX_SEARCH_COUNT);

            // Spring Data Redis Point expects (longitude, latitude).
            GeoReference<String> center = GeoReference.fromCoordinate(new Point(lng, lat));
            Distance radius = new Distance(radiusKm, Metrics.KILOMETERS);

            List<NearbyRider> onlineCandidates = List.of();
            while (true) {
                GeoSearchCommandArgs args = GeoSearchCommandArgs.newGeoSearchArgs()
                        .includeDistance()
                        .includeCoordinates()
                        .sortAscending()
                        .limit(searchCount);
                GeoResults<GeoLocation<String>> results = redisTemplate.opsForGeo().search(GEO_KEY, center, radius, args);
                if (results == null || results.getContent().isEmpty()) {
                    return List.of();
                }

                List<GeoResult<GeoLocation<String>>> content = results.getContent();
                List<UUID> riderIds = content.stream()
                        .map(r -> UUID.fromString(r.getContent().getName()))
                        .toList();

                // Batch ZSCORE + EXISTS snapshot for all candidates in one Redis pipeline round trip.
                byte[] lastSeenKeyBytes = LAST_SEEN_KEY.getBytes(StandardCharsets.UTF_8);
                List<Object> meta = redisTemplate.executePipelined((RedisCallback<Object>) connection -> {
                    for (UUID riderId : riderIds) {
                        byte[] memberBytes = riderId.toString().getBytes(StandardCharsets.UTF_8);
                        byte[] snapBytes = snapshotKey(riderId).getBytes(StandardCharsets.UTF_8);
                        connection.zSetCommands().zScore(lastSeenKeyBytes, memberBytes);
                        connection.keyCommands().exists(snapBytes);
                    }
                    return null;
                });

                List<NearbyRider> filtered = new ArrayList<>();
                for (int i = 0; i < content.size(); i++) {
                    Double lastSeenScore = (Double) meta.get(i * 2);
                    Boolean hasSnapshot = (Boolean) meta.get(i * 2 + 1);
                    if (lastSeenScore == null || !Boolean.TRUE.equals(hasSnapshot)) {
                        continue;
                    }
                    long lastSeenMs = lastSeenScore.longValue();
                    if ((nowMs - lastSeenMs) >= thresholdMs) {
                        continue;
                    }
                    GeoResult<GeoLocation<String>> entry = content.get(i);
                    Point point = entry.getContent().getPoint();
                    double distanceMeters = entry.getDistance() == null
                            ? 0.0
                            : entry.getDistance().in(Metrics.KILOMETERS).getValue() * 1000.0;
                    filtered.add(new NearbyRider(
                            riderIds.get(i),
                            point.getY(), // latitude
                            point.getX(), // longitude
                            distanceMeters,
                            Instant.ofEpochMilli(lastSeenMs)
                    ));
                }

                filtered.sort(Comparator.comparingDouble(NearbyRider::distanceMeters)
                        .thenComparing(NearbyRider::riderId));
                onlineCandidates = filtered;

                if (onlineCandidates.size() >= limit || content.size() < searchCount || searchCount >= MAX_SEARCH_COUNT) {
                    break;
                }
                searchCount = Math.min(searchCount * 2, MAX_SEARCH_COUNT);
            }

            return onlineCandidates.size() > limit
                    ? List.copyOf(onlineCandidates.subList(0, limit))
                    : List.copyOf(onlineCandidates);
        } catch (DataAccessException ex) {
            log.warn("Redis GEOSEARCH failed: {}", ex.getClass().getSimpleName());
            throw unavailable();
        }
    }

    @Override
    public int cleanupStaleRiders(int batchSize) {
        if (batchSize <= 0) {
            return 0;
        }
        Long nowMs = currentRedisTimeMs();
        long thresholdMs = properties.offlineThresholdMillis();
        double maxStaleScore = (double) (nowMs - thresholdMs);

        Set<String> candidateMembers = redisTemplate.opsForZSet()
                .rangeByScore(LAST_SEEN_KEY, Double.NEGATIVE_INFINITY, maxStaleScore, 0, batchSize);
        if (candidateMembers == null || candidateMembers.isEmpty()) {
            return 0;
        }

        int removed = 0;
        String thresholdStr = Long.toString(thresholdMs);
        for (String member : candidateMembers) {
            UUID riderId;
            try {
                riderId = UUID.fromString(member);
            } catch (IllegalArgumentException ex) {
                continue;
            }
            Long result = redisTemplate.execute(
                    cleanupStaleRiderScript,
                    List.of(GEO_KEY, LAST_SEEN_KEY, snapshotKey(riderId)),
                    member,
                    thresholdStr
            );
            if (result != null && result == 1L) {
                removed++;
            }
        }
        return removed;
    }

    public long currentRedisTimeMs() {
        Long timeMs = redisTemplate.execute((RedisCallback<Long>) connection -> connection.serverCommands().time());
        if (timeMs == null) {
            throw unavailable();
        }
        return timeMs;
    }

    private void bestEffortCleanup(List<UUID> riderIds) {
        try {
            removeLocations(riderIds);
        } catch (Exception ignored) {
            // Original exception is surfaced to caller.
        }
    }

    private static String plainDouble(double value) {
        return BigDecimal.valueOf(value).toPlainString();
    }

    private static ApiException unavailable() {
        return new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "LOCATION_STORE_UNAVAILABLE",
                "Location store is temporarily unavailable"
        );
    }
}
