
package com.tomatolive.rider.service;

import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.rider.config.RiderProperties;
import com.tomatolive.rider.dto.LocationUpdateResponse;
import com.tomatolive.rider.dto.NearbyRider;
import com.tomatolive.rider.dto.RiderHeartbeatResponse;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.tracking.event.RiderLocationUpdatedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RiderServiceTest {

    private static final Instant FIXED_NOW =
            Instant.ofEpochSecond(1_700_000_000L);

    @Mock
    private RiderRepository riderRepository;

    @Mock
    private RiderLocationStore locationStore;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    private RiderService riderService;

    @BeforeEach
    void setUp() {
        riderService = new RiderService(
                riderRepository,
                locationStore,
                new RiderProperties(60, 5.0),
                eventPublisher,
                Clock.fixed(FIXED_NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void updateLocation_publishesEventAndSavesPostgresForOwner() {
        Rider rider = rider(1L, 100L, 2, 0, true);
        when(riderRepository.findById(1L)).thenReturn(Optional.of(rider));

        LocationUpdateResponse response =
                riderService.updateLocation(1L, 28.6139, 77.2090, 100L, false);

        assertEquals(1L, response.riderId());
        assertEquals(28.6139, response.lat());
        assertEquals(77.2090, response.lng());
        assertTrue(response.online());
        assertEquals(FIXED_NOW, response.updatedAt());

        verify(eventPublisher).publishEvent(
                new RiderLocationUpdatedEvent(1L, 28.6139, 77.2090, FIXED_NOW)
        );
        verifyNoInteractions(locationStore);
        verify(riderRepository).save(rider);

        assertEquals(28.6139, rider.getLastLat());
        assertEquals(77.2090, rider.getLastLng());
        assertEquals(FIXED_NOW, rider.getLastLocationAt());
    }

    @Test
    void updateLocation_forbidsDifferentRiderUser() {
        Rider rider = rider(1L, 100L, 2, 0, true);
        when(riderRepository.findById(1L)).thenReturn(Optional.of(rider));

        assertThrows(
                AccessDeniedException.class,
                () -> riderService.updateLocation(1L, 28.6, 77.2, 999L, false)
        );

        verifyNoInteractions(locationStore);
        verify(riderRepository, never()).save(any());
    }

    @Test
    void updateLocation_forbidsNonAdminWhenRiderHasNoLinkedUser() {
        Rider rider = rider(1L, null, 2, 0, true);
        when(riderRepository.findById(1L)).thenReturn(Optional.of(rider));

        assertThrows(
                AccessDeniedException.class,
                () -> riderService.updateLocation(1L, 28.6, 77.2, 999L, false)
        );

        verifyNoInteractions(locationStore);
        verify(riderRepository, never()).save(any());
    }

    @Test
    void updateLocation_allowsAdminForAnyRider() {
        Rider rider = rider(1L, 100L, 2, 0, true);
        when(riderRepository.findById(1L)).thenReturn(Optional.of(rider));

        LocationUpdateResponse response =
                riderService.updateLocation(1L, 28.6, 77.2, 1L, true);

        assertTrue(response.online());

        verify(eventPublisher).publishEvent(
                new RiderLocationUpdatedEvent(1L, 28.6, 77.2, FIXED_NOW)
        );
        verifyNoInteractions(locationStore);
        verify(riderRepository).save(rider);
    }

    @Test
    void updateLocation_throwsNotFoundWhenRiderMissing() {
        when(riderRepository.findById(77L)).thenReturn(Optional.empty());

        assertThrows(
                ResourceNotFoundException.class,
                () -> riderService.updateLocation(77L, 28.6, 77.2, 1L, true)
        );

        verifyNoInteractions(locationStore);
    }

    @Test
    void findNearestEligibleRiders_filtersUnavailableAndFullCapacityWhilePreservingOrder() {
        NearbyRider c1 = new NearbyRider(1L, 0.2, 28.61, 77.21);
        NearbyRider c2 = new NearbyRider(2L, 0.4, 28.62, 77.22);
        NearbyRider c3 = new NearbyRider(3L, 0.8, 28.63, 77.23);
        NearbyRider c4 = new NearbyRider(4L, 1.2, 28.64, 77.24);

        when(locationStore.findNearestOnlineRiders(28.6, 77.2, 5.0, 6))
                .thenReturn(List.of(c1, c2, c3, c4));

        when(riderRepository.findDispatchEligibleByIds(
                eq(List.of(1L, 2L, 3L, 4L)),
                eq(com.tomatolive.dispatch.entity.DispatchOffer.Status.PENDING),
                any()
        )).thenReturn(List.of(
                rider(3L, 30L, 2, 1, true),
                rider(4L, 40L, 2, 0, true)
        ));

        List<NearbyRider> eligible =
                riderService.findNearestEligibleRiders(28.6, 77.2, 5.0, 2);

        assertEquals(
                List.of(3L, 4L),
                eligible.stream().map(NearbyRider::riderId).toList()
        );
    }

    @Test
    void heartbeat_refreshesGeoAndTtlWithoutSavingToPostgres() {
        Rider rider = rider(9L, 21L, 2, 0, true);
        rider.recordLocation(26.4499, 80.3319, FIXED_NOW.minusSeconds(50));

        when(riderRepository.findById(9L)).thenReturn(Optional.of(rider));

        RiderHeartbeatResponse response = riderService.heartbeat(9L, 21L, false);

        assertEquals(9L, response.riderId());
        assertTrue(response.online());
        assertEquals(FIXED_NOW, response.heartbeatAt());

        verify(locationStore).saveLocation(
                9L, 26.4499, 80.3319, FIXED_NOW
        );
        verify(riderRepository, never()).save(any());
    }

    @Test
    void heartbeat_rejectsWhenNoSavedLocation() {
        Rider rider = rider(9L, 21L, 2, 0, true);
        when(riderRepository.findById(9L)).thenReturn(Optional.of(rider));

        assertThrows(
                IllegalStateException.class,
                () -> riderService.heartbeat(9L, 21L, false)
        );

        verifyNoInteractions(locationStore);
    }

    @Test
    void heartbeat_forbidsDifferentOrUnlinkedRiderAndAllowsAdmin() {
        Rider owned = rider(9L, 21L, 2, 0, true);
        owned.recordLocation(26.4499, 80.3319, FIXED_NOW);

        when(riderRepository.findById(9L)).thenReturn(Optional.of(owned));

        assertThrows(
                AccessDeniedException.class,
                () -> riderService.heartbeat(9L, 99L, false)
        );

        assertTrue(riderService.heartbeat(9L, 1L, true).online());

        Rider unlinked = rider(10L, null, 2, 0, true);
        unlinked.recordLocation(26.4505, 80.3325, FIXED_NOW);

        when(riderRepository.findById(10L)).thenReturn(Optional.of(unlinked));

        assertThrows(
                AccessDeniedException.class,
                () -> riderService.heartbeat(10L, 21L, false)
        );
    }

    private Rider rider(
            Long id,
            Long userId,
            int capacity,
            int activeOrders,
            boolean available
    ) {
        Rider rider = new Rider(userId, "Rider " + id, capacity);

        ReflectionTestUtils.setField(rider, "id", id);
        rider.setActiveOrders(activeOrders);
        rider.setAvailable(available);

        return rider;
    }
}
