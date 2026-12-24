package com.tomatolive.rider.service;

import com.tomatolive.rider.config.RiderProperties;
import com.tomatolive.rider.dto.NearbyRider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.geo.*;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Service
public class RiderLocationStore {

    private static final Logger log = LoggerFactory.getLogger(RiderLocationStore.class);

    public static final String GEO_KEY = "riders:geo";
    private static final String HEARTBEAT_PREFIX = "rider:heartbeat:";

    private final StringRedisTemplate redisTemplate;
    private final RiderProperties riderProperties;

    public RiderLocationStore(StringRedisTemplate redisTemplate, RiderProperties riderProperties) {
        this.redisTemplate = redisTemplate;
        this.riderProperties = riderProperties;
    }

    public void saveLocation(Long riderId, double lat, double lng, Instant timestamp) {
        String member = String.valueOf(riderId);
        // IMPORTANT: Redis GEO stores coordinates as (longitude, latitude), NOT (lat, lng).
        redisTemplate.opsForGeo().add(GEO_KEY, new Point(lng, lat), member);

        // Redis sorted sets (GEO) cannot expire individual members, so we keep a separate
        // 60s TTL heartbeat key per rider to detect offline riders automatically.
        redisTemplate.opsForValue().set(
                heartbeatKey(riderId),
                String.valueOf(timestamp.getEpochSecond()),
                Duration.ofSeconds(riderProperties.offlineTimeoutSeconds())
        );
    }

    public boolean isOnline(Long riderId) {
        return Boolean.TRUE.equals(redisTemplate.hasKey(heartbeatKey(riderId)));
    }

    public List<NearbyRider> findNearestOnlineRiders(double lat, double lng, double radiusKm, int limit) {
        if (limit <= 0) {
            return List.of();
        }

        // Over-fetch slightly so stale (offline) riders filtered out below still leave enough candidates.
        int fetchCount = Math.max(limit * 2, limit);
        GeoReference<String> reference = GeoReference.fromCoordinate(lng, lat);
        Distance radius = new Distance(radiusKm, Metrics.KILOMETERS);
        RedisGeoCommands.GeoSearchCommandArgs args = RedisGeoCommands.GeoSearchCommandArgs
                .newGeoSearchArgs()
                .includeDistance()
                .includeCoordinates()
                .sortAscending()
                .limit(fetchCount);

        GeoResults<RedisGeoCommands.GeoLocation<String>> results =
                redisTemplate.opsForGeo().search(GEO_KEY, reference, radius, args);

        if (results == null || results.getContent().isEmpty()) {
            log.info(
                    "Redis GEO search returned 0 riders near ({}, {}) within {} km",
                    lat,
                    lng,
                    radiusKm
            );
            return List.of();
        }

        List<GeoResult<RedisGeoCommands.GeoLocation<String>>> content = results.getContent();
        List<String> heartbeatKeys = content.stream()
                .map(r -> HEARTBEAT_PREFIX + r.getContent().getName())
                .toList();

        // Batch heartbeat check in one Redis MGET round-trip instead of N individual EXISTS calls.
        List<String> heartbeats = redisTemplate.opsForValue().multiGet(heartbeatKeys);

        List<NearbyRider> onlineRiders = new ArrayList<>();
        List<String> staleMembers = new ArrayList<>();

        for (int i = 0; i < content.size(); i++) {
            GeoResult<RedisGeoCommands.GeoLocation<String>> item = content.get(i);
            String member = item.getContent().getName();
            boolean alive = heartbeats != null && i < heartbeats.size() && heartbeats.get(i) != null;

            if (!alive) {
                staleMembers.add(member);
                continue;
            }

            if (onlineRiders.size() < limit) {
                Point point = item.getContent().getPoint();
                double distanceKm = item.getDistance() != null ? item.getDistance().getValue() : 0.0;
                onlineRiders.add(new NearbyRider(
                        Long.parseLong(member),
                        distanceKm,
                        point != null ? point.getY() : lat,
                        point != null ? point.getX() : lng
                ));
            }
        }

        // Lazily prune expired riders from the GEO sorted set to prevent stale member buildup.
        if (!staleMembers.isEmpty()) {
            redisTemplate.opsForGeo().remove(GEO_KEY, staleMembers.toArray(String[]::new));
            log.info(
                    "Pruned {} offline riders from Redis GEO (expired heartbeat): {}",
                    staleMembers.size(),
                    staleMembers
            );
        }

        log.debug(
                "Redis GEO search near ({}, {}) within {} km: geoMatches={}, online={}, expired={}",
                lat,
                lng,
                radiusKm,
                content.size(),
                onlineRiders.size(),
                staleMembers.size()
        );

        return onlineRiders;
    }

    private String heartbeatKey(Long riderId) {
        return HEARTBEAT_PREFIX + riderId;
    }
}
