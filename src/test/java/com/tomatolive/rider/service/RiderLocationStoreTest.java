package com.tomatolive.rider.service;

import com.tomatolive.rider.config.RiderProperties;
import com.tomatolive.rider.dto.NearbyRider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.geo.*;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.GeoOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.domain.geo.GeoReference;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RiderLocationStoreTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private GeoOperations<String, String> geoOps;

    @Mock
    private ValueOperations<String, String> valueOps;

    private RiderLocationStore store;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForGeo()).thenReturn(geoOps);
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        store = new RiderLocationStore(redisTemplate, new RiderProperties(60, 5.0));
    }

    @Test
    void saveLocation_storesLngLatOrderInGeoAndSets60sHeartbeatTtl() {
        Instant ts = Instant.ofEpochSecond(1_700_000_000L);

        store.saveLocation(7L, 28.6139, 77.2090, ts);

        ArgumentCaptor<Point> pointCaptor = ArgumentCaptor.forClass(Point.class);
        verify(geoOps).add(eq(RiderLocationStore.GEO_KEY), pointCaptor.capture(), eq("7"));
        // Redis Point.x is longitude, Point.y is latitude
        assertEquals(77.2090, pointCaptor.getValue().getX(), 0.0001);
        assertEquals(28.6139, pointCaptor.getValue().getY(), 0.0001);

        verify(valueOps).set("rider:heartbeat:7", "1700000000", Duration.ofSeconds(60));
    }

    @Test
    void isOnline_checksHeartbeatKeyExistence() {
        when(redisTemplate.hasKey("rider:heartbeat:1")).thenReturn(true);
        when(redisTemplate.hasKey("rider:heartbeat:2")).thenReturn(false);

        assertTrue(store.isOnline(1L));
        assertFalse(store.isOnline(2L));
    }

    @Test
    void findNearestOnlineRiders_filtersExpiredRidersAndPrunesStaleMembers() {
        GeoResult<RedisGeoCommands.GeoLocation<String>> online1 =
                geoResult("1", 77.2090, 28.6139, 0.2);
        GeoResult<RedisGeoCommands.GeoLocation<String>> offline2 =
                geoResult("2", 77.2100, 28.6145, 0.5);
        GeoResult<RedisGeoCommands.GeoLocation<String>> online3 =
                geoResult("3", 77.2150, 28.6200, 1.1);

        GeoResults<RedisGeoCommands.GeoLocation<String>> results =
                new GeoResults<>(List.of(online1, offline2, online3));

        when(geoOps.search(
                eq(RiderLocationStore.GEO_KEY),
                any(GeoReference.class),
                any(Distance.class),
                any(RedisGeoCommands.GeoSearchCommandArgs.class)
        )).thenReturn(results);
        when(valueOps.multiGet(List.of("rider:heartbeat:1", "rider:heartbeat:2", "rider:heartbeat:3")))
                .thenReturn(Arrays.asList("1700000000", null, "1700000000"));

        List<NearbyRider> nearby = store.findNearestOnlineRiders(28.6130, 77.2085, 5.0, 2);

        assertEquals(2, nearby.size());
        assertEquals(1L, nearby.get(0).riderId());
        assertEquals(28.6139, nearby.get(0).lat(), 0.0001);
        assertEquals(77.2090, nearby.get(0).lng(), 0.0001);
        assertEquals(0.2, nearby.get(0).distanceKm(), 0.0001);
        assertEquals(3L, nearby.get(1).riderId());

        // Stale member "2" is lazily removed from riders:geo
        verify(geoOps).remove(RiderLocationStore.GEO_KEY, "2");
    }

    @Test
    void findNearestOnlineRiders_returnsEmptyWhenNoMatches() {
        when(geoOps.search(
                eq(RiderLocationStore.GEO_KEY),
                any(GeoReference.class),
                any(Distance.class),
                any(RedisGeoCommands.GeoSearchCommandArgs.class)
        )).thenReturn(new GeoResults<>(List.of()));

        List<NearbyRider> nearby = store.findNearestOnlineRiders(28.6, 77.2, 5.0, 5);

        assertTrue(nearby.isEmpty());
        verify(valueOps, never()).multiGet(anyList());
    }

    private GeoResult<RedisGeoCommands.GeoLocation<String>> geoResult(
            String name, double lng, double lat, double distanceKm
    ) {
        RedisGeoCommands.GeoLocation<String> location =
                new RedisGeoCommands.GeoLocation<>(name, new Point(lng, lat));
        return new GeoResult<>(location, new Distance(distanceKm, Metrics.KILOMETERS));
    }
}
