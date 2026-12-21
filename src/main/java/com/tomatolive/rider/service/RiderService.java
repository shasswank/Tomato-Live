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

import java.time.Clock;
import java.time.Instant;
import java.util.List;

@Service
public class RiderService {

    private final RiderRepository riderRepository;
    private final RiderLocationStore locationStore;
    private final RiderProperties riderProperties;
    private final Clock clock;

    @Autowired
    public RiderService(
            RiderRepository riderRepository,
            RiderLocationStore locationStore,
            RiderProperties riderProperties
    ) {
        this(riderRepository, locationStore, riderProperties, Clock.systemUTC());
    }

    RiderService(
            RiderRepository riderRepository,
            RiderLocationStore locationStore,
            RiderProperties riderProperties,
            Clock clock
    ) {
        this.riderRepository = riderRepository;
        this.locationStore = locationStore;
        this.riderProperties = riderProperties;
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
        // Write hot proximity/heartbeat state to Redis GEO + TTL key.
        locationStore.saveLocation(riderId, lat, lng, now);

        // Persist last-known coordinates in PostgreSQL for durability, tracking fallback, and support queries.
        rider.recordLocation(lat, lng, now);
        riderRepository.save(rider);

        return new LocationUpdateResponse(riderId, lat, lng, true, now);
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
        var ridersById = riderRepository.findAllById(candidateIds).stream()
                .collect(java.util.stream.Collectors.toMap(Rider::getId, r -> r));

        return candidates.stream()
                .filter(c -> {
                    Rider rider = ridersById.get(c.riderId());
                    return rider != null && rider.isAvailable() && rider.hasCapacity();
                })
                .limit(limit)
                .toList();
    }

    public double getDefaultSearchRadiusKm() {
        return riderProperties.defaultSearchRadiusKm();
    }
}
