package com.tomatolive.rider.service;

import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.rider.config.RiderProperties;
import com.tomatolive.rider.dto.LocationUpdateResponse;
import com.tomatolive.rider.dto.NearbyRider;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.tomatolive.rider.dto.RiderHeartbeatResponse;
import com.tomatolive.tracking.event.RiderLocationUpdatedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;


import java.time.Clock;
import java.time.Instant;
import java.util.List;

@Service
public class RiderService {

    private static final Logger log = LoggerFactory.getLogger(RiderService.class);

    private final RiderRepository riderRepository;
    private final RiderLocationStore locationStore;
    private final RiderProperties riderProperties;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    @Autowired
    public RiderService(
            RiderRepository riderRepository,
            RiderLocationStore locationStore,
            RiderProperties riderProperties,
            ApplicationEventPublisher eventPublisher
    ) {
        this(riderRepository, locationStore, riderProperties, eventPublisher, Clock.systemUTC());
    }

    RiderService(
            RiderRepository riderRepository,
            RiderLocationStore locationStore,
            RiderProperties riderProperties,
            Clock clock
    ) {
        this(riderRepository, locationStore, riderProperties, event -> {}, clock);
    }

    RiderService(
            RiderRepository riderRepository,
            RiderLocationStore locationStore,
            RiderProperties riderProperties,
            ApplicationEventPublisher eventPublisher,
            Clock clock
    ) {
        this.riderRepository = riderRepository;
        this.locationStore = locationStore;
        this.riderProperties = riderProperties;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
    }

    @Transactional
    public LocationUpdateResponse updateLocation(
            Long riderId,
            double lat,
            double lng,
            Long requesterUserId,
            boolean isAdmin
    ) {
        Rider rider = riderRepository.findById(riderId)
                .orElseThrow(() -> new ResourceNotFoundException("Rider not found with ID: " + riderId));


        if (!isAdmin && (rider.getUserId() == null
                || !rider.getUserId().equals(requesterUserId))) {
            throw new AccessDeniedException("You cannot update another rider's location");
        }

        Instant now = clock.instant();
        // Persist coordinates in PostgreSQL first.
        rider.recordLocation(lat, lng, now);
        riderRepository.save(rider);

        // Redis GEO/heartbeat and SSE updates happen AFTER transaction commit.
        eventPublisher.publishEvent(
                new RiderLocationUpdatedEvent(riderId, lat, lng, now)
        );

        return new LocationUpdateResponse(riderId, lat, lng, true, now);
    }

    @Transactional(readOnly = true)
    public RiderHeartbeatResponse heartbeat(
            Long riderId,
            Long requesterUserId,
            boolean isAdmin
    ) {
        Rider rider = riderRepository.findById(riderId)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Rider not found with ID: " + riderId
                        )
                );

        // Verify rider ownership.
        if (!isAdmin && (rider.getUserId() == null
                || !rider.getUserId().equals(requesterUserId))) {
            throw new AccessDeniedException(
                    "You cannot send a heartbeat for another rider"
            );
        }

        // A heartbeat requires previously saved GPS coordinates.
        if (rider.getLastLat() == null || rider.getLastLng() == null) {
            throw new IllegalStateException(
                    "Rider location is not available. Update location first."
            );
        }

        Instant now = clock.instant();

        // Restore GEO membership and refresh the heartbeat TTL.
        locationStore.saveLocation(
                riderId,
                rider.getLastLat(),
                rider.getLastLng(),
                now
        );

        return new RiderHeartbeatResponse(riderId, true, now);
    }

    @Transactional(readOnly = true)
    public List<NearbyRider> findNearestEligibleRiders(double lat, double lng, double radiusKm, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        // Over-fetch from Redis GEO so busy/unavailable nearest riders don't hide eligible ones nearby.
        int fetchLimit = Math.min(limit * 3, 200);
        List<NearbyRider> candidates = locationStore.findNearestOnlineRiders(lat, lng, radiusKm, fetchLimit);
        if (candidates.isEmpty()) {
            return List.of();
        }

        List<Long> candidateIds = candidates.stream().map(NearbyRider::riderId).toList();
        var ridersById = riderRepository.findDispatchEligibleByIds(
                        candidateIds,
                        com.tomatolive.dispatch.entity.DispatchOffer.Status.PENDING,
                        java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC)
                ).stream()
                .collect(java.util.stream.Collectors.toMap(Rider::getId, r -> r));

        List<NearbyRider> eligible = new java.util.ArrayList<>();
        int missingCount = 0;
        int unavailableCount = 0;
        int atCapacityCount = 0;

        for (NearbyRider candidate : candidates) {
            Rider rider = ridersById.get(candidate.riderId());
            if (rider == null) {
                missingCount++;
                log.debug("Rejected candidate rider {}: not found in database", candidate.riderId());
                continue;
            }
            if (!rider.isAvailable()) {
                unavailableCount++;
                log.debug("Rejected candidate rider {}: marked unavailable", candidate.riderId());
                continue;
            }
            if (!rider.hasCapacity()) {
                atCapacityCount++;
                log.debug(
                        "Rejected candidate rider {}: at capacity ({}/{})",
                        candidate.riderId(),
                        rider.getActiveOrders(),
                        rider.getCapacity()
                );
                continue;
            }
            if (eligible.size() < limit) {
                eligible.add(candidate);
            }
        }

        if (eligible.isEmpty()) {
            log.info(
                    "No eligible riders near ({}, {}) within {} km after DB filtering: onlineCandidates={}, missingInDb={}, unavailable={}, atCapacity={}",
                    lat,
                    lng,
                    radiusKm,
                    candidates.size(),
                    missingCount,
                    unavailableCount,
                    atCapacityCount
            );
        }

        return eligible;
    }



    public double getDefaultSearchRadiusKm() {
        return riderProperties.defaultSearchRadiusKm();
    }
}
