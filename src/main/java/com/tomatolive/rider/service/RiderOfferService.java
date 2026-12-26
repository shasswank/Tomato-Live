
package com.tomatolive.rider.service;

import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.dispatch.entity.DispatchOffer;
import com.tomatolive.dispatch.repository.DispatchOfferRepository;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.rider.dto.RiderOffersResponse;
import com.tomatolive.rider.dto.RiderAcceptedOffersResponse;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.tracking.event.OrderTrackingChangedEvent;
import jakarta.persistence.EntityManager;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.stream.Collectors;
import java.util.Map;

@Service
public class RiderOfferService {

    private final RiderRepository riderRepository;
    private final DispatchOfferRepository dispatchOfferRepository;
    private final OrderRepository orderRepository;
    private final EntityManager entityManager;
    private final ApplicationEventPublisher eventPublisher;

    public RiderOfferService(
            RiderRepository riderRepository,
            DispatchOfferRepository dispatchOfferRepository,
            OrderRepository orderRepository,
            EntityManager entityManager,
            ApplicationEventPublisher eventPublisher
    ) {
        this.riderRepository = riderRepository;
        this.dispatchOfferRepository = dispatchOfferRepository;
        this.orderRepository = orderRepository;
        this.entityManager = entityManager;
        this.eventPublisher = eventPublisher;
    }

    @Transactional(readOnly = true)
    public RiderOffersResponse getActiveOffers(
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

        if (!isAdmin && (rider.getUserId() == null
                || !rider.getUserId().equals(requesterUserId))) {
            throw new AccessDeniedException(
                    "You cannot view another rider's offers"
            );
        }

        var offers = dispatchOfferRepository
                .findByRiderIdAndStatusAndExpiresAtAfter(
                        riderId,
                        DispatchOffer.Status.PENDING,
                        OffsetDateTime.now(ZoneOffset.UTC)
                );

        return new RiderOffersResponse(
                offers.stream()
                        .map(offer -> new RiderOffersResponse.Offer(
                                offer.getId(),
                                offer.getOrderId()
                        ))
                        .toList()
        );
    }

    @Transactional
    public RiderAcceptedOffersResponse acceptOffer(
            Long riderId,
            Long offerId,
            Long requesterUserId,
            boolean isAdmin
    ) {
        // 1. Find the offer.
        DispatchOffer offer = dispatchOfferRepository.findById(offerId)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Dispatch offer not found with ID: " + offerId
                        )
                );

        // 2. Verify that this offer belongs to the requested rider.
        if (!offer.getRiderId().equals(riderId)) {
            throw new AccessDeniedException(
                    "This offer does not belong to the specified rider"
            );
        }

        // 3. Lock the order to prevent multiple riders accepting it.
        Order order = orderRepository.findByIdForUpdate(offer.getOrderId())
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Order not found with ID: " + offer.getOrderId()
                        )
                );

        // 4. Lock the rider to protect their capacity.
        Rider rider = riderRepository.findByIdForUpdate(riderId)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Rider not found with ID: " + riderId
                        )
                );

        // Refresh after acquiring the order lock to avoid stale offer state
        // if expiry or another acceptance committed while this request waited.
        entityManager.refresh(offer);

        if (!offer.getRiderId().equals(riderId)
                || !order.getId().equals(offer.getOrderId())) {
            throw new IllegalStateException(
                    "Offer state changed concurrently and cannot be accepted"
            );
        }

        // 5. Verify rider ownership.
        if (!isAdmin && (rider.getUserId() == null
                || !rider.getUserId().equals(requesterUserId))) {
            throw new AccessDeniedException(
                    "You cannot accept another rider's offer"
            );
        }

        // 6. Check offer status and expiry.
        if (offer.getStatus() != DispatchOffer.Status.PENDING) {
            throw new IllegalStateException(
                    "This offer is no longer pending"
            );
        }

        if (!offer.getExpiresAt().isAfter(
                OffsetDateTime.now(ZoneOffset.UTC))) {
            throw new IllegalStateException(
                    "This offer has expired"
            );
        }

        // 7. Ensure the order is still available.
        if (order.getStatus() != OrderStatus.READY) {
            throw new IllegalStateException(
                    "Order is not ready for rider assignment"
            );
        }

        if (order.getAssignedRiderId() != null) {
            throw new IllegalStateException(
                    "Order has already been assigned to another rider"
            );
        }

        // 8. Check rider availability and capacity.
        if (!rider.isAvailable()) {
            throw new IllegalStateException(
                    "Rider is currently unavailable"
            );
        }

        if (!rider.hasCapacity()) {
            throw new IllegalStateException(
                    "Rider has reached maximum order capacity"
            );
        }

        // 9. Assign the rider without changing READY status.
        order.setAssignedRiderId(riderId);
        rider.setActiveOrders(rider.getActiveOrders() + 1);
        offer.accept();

        // 10. Persist all changes in the same transaction.
        orderRepository.save(order);
        riderRepository.save(rider);
        dispatchOfferRepository.save(offer);

        eventPublisher.publishEvent(new OrderTrackingChangedEvent(order.getId()));

        return getAcceptedOffers(riderId);
    }

    private RiderAcceptedOffersResponse getAcceptedOffers(Long riderId) {
        var acceptedOffers = dispatchOfferRepository.findByRiderIdAndStatus(
                riderId, DispatchOffer.Status.ACCEPTED
        );
        var ordersById = orderRepository.findAllById(
                acceptedOffers.stream().map(DispatchOffer::getOrderId).toList()
        ).stream().collect(Collectors.toMap(Order::getId, order -> order));

        var activeAcceptedOffers = acceptedOffers.stream()
                .filter(offer -> ordersById.containsKey(offer.getOrderId()))
                .map(offer -> {
                    Order acceptedOrder = ordersById.get(offer.getOrderId());
                    return Map.entry(offer, acceptedOrder);
                })
                .filter(entry -> entry.getValue().getStatus() == OrderStatus.READY
                        || entry.getValue().getStatus() == OrderStatus.PICKED_UP)
                .map(entry -> new RiderAcceptedOffersResponse.AcceptedOffer(
                        entry.getKey().getId(),
                        entry.getValue().getId(),
                        entry.getValue().getStatus().name(),
                        entry.getValue().getTotal()
                ))
                .toList();

        return new RiderAcceptedOffersResponse(activeAcceptedOffers);
    }
}
