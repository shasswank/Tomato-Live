package com.tomatolive.rider.repository;

import com.tomatolive.dispatch.entity.DispatchOffer;
import com.tomatolive.rider.entity.Rider;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

public interface RiderRepository extends JpaRepository<Rider, Long> {

    Optional<Rider> findByUserId(Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM Rider r WHERE r.id = :riderId")
    Optional<Rider> findByIdForUpdate(@Param("riderId") Long riderId);

    @Query("""
            SELECT r.id
            FROM Rider r
            WHERE r.id IN :riderIds
              AND r.available = true
              AND (
                    r.activeOrders + (
                        SELECT COUNT(o)
                        FROM DispatchOffer o
                        WHERE o.riderId = r.id
                          AND o.status = :pendingStatus
                          AND o.expiresAt > :now
                    )
              ) < r.capacity
            """)
    List<Long> findDispatchEligibleIdsByIds(
            @Param("riderIds") List<Long> riderIds,
            @Param("pendingStatus") DispatchOffer.Status pendingStatus,
            @Param("now") OffsetDateTime now
    );
}
