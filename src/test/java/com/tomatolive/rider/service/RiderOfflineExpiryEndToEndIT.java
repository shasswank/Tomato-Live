package com.tomatolive.rider.service;

import com.tomatolive.auth.dto.AuthResponse;
import com.tomatolive.auth.dto.RegisterRequest;
import com.tomatolive.auth.service.AuthService;
import com.tomatolive.rider.dto.NearbyRider;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.user.entity.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class RiderOfflineExpiryEndToEndIT {

    private static final double TEST_LAT = 12.9716;
    private static final double TEST_LNG = 77.5946;

    @Autowired private AuthService authService;
    @Autowired private RiderRepository riderRepository;
    @Autowired private RiderService riderService;
    @Autowired private RiderLocationStore locationStore;
    @Autowired private StringRedisTemplate redisTemplate;
    @Autowired private JdbcTemplate jdbcTemplate;

    private Long userId;
    private Long riderId;

    @AfterEach
    void cleanup() {
        if (riderId != null) {
            redisTemplate.opsForGeo().remove(RiderLocationStore.GEO_KEY, riderId.toString());
            redisTemplate.delete("rider:heartbeat:" + riderId);
            jdbcTemplate.update("DELETE FROM dispatch_offers WHERE rider_id = ?", riderId);
            jdbcTemplate.update("DELETE FROM riders WHERE id = ?", riderId);
        }
        if (userId != null) {
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
        }
    }

    @Test
    void expiredHeartbeatMakesRiderOfflineAndPrunesGeoMember() {
        AuthResponse auth = authService.register(new RegisterRequest(
                "Offline Expiry Rider",
                "offline-expiry-" + UUID.randomUUID() + "@tomato-live.invalid",
                "OfflinePass123!",
                Role.RIDER
        ));
        userId = auth.userId();

        Rider rider = riderRepository.saveAndFlush(
                new Rider(userId, "Offline Expiry Rider", 2)
        );
        riderId = rider.getId();

        riderService.updateLocation(riderId, TEST_LAT, TEST_LNG, userId, false);
        riderService.heartbeat(riderId, userId, false);

        String heartbeatKey = "rider:heartbeat:" + riderId;
        Long configuredTtl = redisTemplate.getExpire(heartbeatKey);
        assertNotNull(configuredTtl);
        assertTrue(configuredTtl > 0 && configuredTtl <= 60,
                "Production heartbeat TTL must not exceed 60 seconds");

        assertTrue(locationStore.isOnline(riderId));
        assertNotNull(redisTemplate.opsForGeo().position(
                RiderLocationStore.GEO_KEY, riderId.toString()
        ).getFirst());

        // Keep the production TTL at 60 seconds, but shorten this test key so CI
        // verifies real Redis expiry without sleeping for a full minute.
        assertTrue(redisTemplate.expire(heartbeatKey, Duration.ofSeconds(1)));
        awaitOffline(heartbeatKey);

        assertFalse(locationStore.isOnline(riderId));
        List<NearbyRider> nearby = locationStore.findNearestOnlineRiders(
                TEST_LAT, TEST_LNG, 1.0, 10
        );
        assertTrue(nearby.stream().noneMatch(candidate -> candidate.riderId().equals(riderId)),
                "A rider with an expired heartbeat must never be returned as online");

        List<?> geoPositions = redisTemplate.opsForGeo().position(
                RiderLocationStore.GEO_KEY, riderId.toString()
        );
        assertTrue(
                geoPositions == null || geoPositions.isEmpty() || geoPositions.getFirst() == null,
                "Expired rider must be lazily removed from the Redis GEO index"
        );
    }

    private void awaitOffline(String heartbeatKey) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            if (!Boolean.TRUE.equals(redisTemplate.hasKey(heartbeatKey))) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                fail("Interrupted while waiting for Redis heartbeat expiry", interrupted);
            }
        }
        fail("Redis heartbeat key did not expire within five seconds");
    }
}
