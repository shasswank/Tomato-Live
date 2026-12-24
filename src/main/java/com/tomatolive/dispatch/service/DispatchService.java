
package com.tomatolive.dispatch.service;

import com.tomatolive.dispatch.entity.DispatchOffer;
import com.tomatolive.dispatch.repository.DispatchOfferRepository;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.restaurant.entity.RestaurantLocation;
import com.tomatolive.restaurant.service.RestaurantLocationService;
import com.tomatolive.rider.dto.NearbyRider;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.rider.service.RiderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
public class DispatchService {

    private static final Logger log =
            LoggerFactory.getLogger(DispatchService.class);

    private static final int MAX_CANDIDATES = 200;
    private static final long OFFER_TIMEOUT_SECONDS = 30;

    private final OrderRepository orderRepository;
    private final DispatchOfferRepository dispatchOfferRepository;
    private final RiderService riderService;
    private final RiderRepository riderRepository;
    private final RestaurantLocationService restaurantLocationService;

    public DispatchService(
            OrderRepository orderRepository,
            DispatchOfferRepository dispatchOfferRepository,
            RiderService riderService,
            RiderRepository riderRepository,
            RestaurantLocationService restaurantLocationService
    ) {
        this.orderRepository = orderRepository;
        this.dispatchOfferRepository = dispatchOfferRepository;
        this.riderService = riderService;
        this.riderRepository = riderRepository;
        this.restaurantLocationService = restaurantLocationService;
    }

    @Transactional
    public void createNextOffer(Long orderId) {

        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "Order not found: " + orderId
                        )
                );

        if (order.getStatus() != OrderStatus.READY) {
            log.info("Skipping dispatch for order {} because status is {}",
                    orderId, order.getStatus());
            return;
        }

        if (order.getAssignedRiderId() != null) {
            log.info("Order {} already has an assigned rider", orderId);
            return;
        }

        boolean pendingOfferExists =
                dispatchOfferRepository.findByOrderIdAndStatus(
                        orderId,
                        DispatchOffer.Status.PENDING
                ).isPresent();

        if (pendingOfferExists) {
            log.info("Order {} already has a pending rider offer", orderId);
            return;
        }

        RestaurantLocation pickupLocation =
                restaurantLocationService.getLocation(
                        order.getRestaurantUserId()
                );

        double searchRadiusKm = riderService.getDefaultSearchRadiusKm();

        List<NearbyRider> nearbyRiders =
                riderService.findNearestEligibleRiders(
                        pickupLocation.getLatitude(),
                        pickupLocation.getLongitude(),
                        searchRadiusKm,
                        MAX_CANDIDATES
                );

        Set<Long> previouslyOfferedRiderIds = new HashSet<>();

        dispatchOfferRepository.findByOrderId(orderId)
                .forEach(offer ->
                        previouslyOfferedRiderIds.add(offer.getRiderId())
                );

        // A pending offer reserves one unit of rider capacity. Lock the rider row
        // before checking reservations so concurrent orders cannot overbook the
        // same rider while creating offers.
        NearbyRider selectedRider = null;
        for (NearbyRider candidate : nearbyRiders) {
            if (previouslyOfferedRiderIds.contains(candidate.riderId())) {
                continue;
            }

            Rider lockedRider = riderRepository.findByIdForUpdate(candidate.riderId())
                    .orElse(null);
            if (lockedRider == null || !lockedRider.isAvailable()) {
                continue;
            }

            long pendingReservations =
                    dispatchOfferRepository.countByRiderIdAndStatusAndExpiresAtAfter(
                            lockedRider.getId(),
                            DispatchOffer.Status.PENDING,
                            OffsetDateTime.now(ZoneOffset.UTC)
                    );
            if (lockedRider.getActiveOrders() + pendingReservations >= lockedRider.getCapacity()) {
                continue;
            }

            selectedRider = candidate;
            break;
        }

        if (selectedRider == null) {
            log.warn(
                    "No eligible new rider found for order {} (restaurantUserId={}, pickup=({}, {}), radiusKm={}, eligibleCandidates={}, previouslyOffered={})",
                    orderId,
                    order.getRestaurantUserId(),
                    pickupLocation.getLatitude(),
                    pickupLocation.getLongitude(),
                    searchRadiusKm,
                    nearbyRiders.size(),
                    previouslyOfferedRiderIds.size()
            );
            return;
        }

        OffsetDateTime expiresAt = OffsetDateTime.now(ZoneOffset.UTC)
                .plusSeconds(OFFER_TIMEOUT_SECONDS);

        DispatchOffer offer = new DispatchOffer(
                orderId,
                selectedRider.riderId(),
                expiresAt
        );

        dispatchOfferRepository.saveAndFlush(offer);

        log.info(
                "Created dispatch offer {} for order {} and rider {}. Expires at {}",
                offer.getId(),
                orderId,
                selectedRider.riderId(),
                expiresAt
        );
    }
}
