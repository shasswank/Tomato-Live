package com.tomatolive.dispatch.repository;

import com.tomatolive.dispatch.entity.DispatchOffer;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

public interface DispatchOfferRepository
        extends JpaRepository<DispatchOffer, Long> {

    List<DispatchOffer> findByOrderId(Long orderId);

    List<DispatchOffer> findByRiderIdAndStatus(Long riderId, DispatchOffer.Status status);

    List<DispatchOffer> findByRiderIdAndStatusAndExpiresAtAfter(
            Long riderId,
            DispatchOffer.Status status,
            OffsetDateTime now
    );

    Optional<DispatchOffer> findByOrderIdAndStatus(
            Long orderId,
            DispatchOffer.Status status
    );

    boolean existsByOrderIdAndRiderId(
            Long orderId,
            Long riderId
    );

    long countByRiderIdAndStatusAndExpiresAtAfter(
            Long riderId,
            DispatchOffer.Status status,
            OffsetDateTime now
    );

    List<DispatchOffer> findByStatusAndExpiresAtBefore(
            DispatchOffer.Status status,
            OffsetDateTime now
    );
}
