
package com.tomatolive.dispatch.entity;

import jakarta.persistence.*;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

@Entity
@Table(
        name = "dispatch_offers",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uq_dispatch_offer_order_rider",
                        columnNames = {"order_id", "rider_id"}
                )
        }
)
public class DispatchOffer {

    public enum Status {
        PENDING,
        ACCEPTED,
        EXPIRED,
        REJECTED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_id", nullable = false)
    private Long orderId;

    @Column(name = "rider_id", nullable = false)
    private Long riderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status = Status.PENDING;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "expires_at", nullable = false)
    private OffsetDateTime expiresAt;

    @Column(name = "accepted_at")
    private OffsetDateTime acceptedAt;

    protected DispatchOffer() {
    }

    public DispatchOffer(Long orderId, Long riderId, OffsetDateTime expiresAt) {
        this.orderId = orderId;
        this.riderId = riderId;
        this.expiresAt = expiresAt;
        this.status = Status.PENDING;
    }

    @PrePersist
    protected void onCreate() {
        this.createdAt = OffsetDateTime.now(ZoneOffset.UTC);
    }

    public void accept() {
        this.status = Status.ACCEPTED;
        this.acceptedAt = OffsetDateTime.now(ZoneOffset.UTC);
    }

    public void expire() {
        this.status = Status.EXPIRED;
    }

    public void reject() {
        this.status = Status.REJECTED;
    }

    public Long getId() {
        return id;
    }

    public Long getOrderId() {
        return orderId;
    }

    public Long getRiderId() {
        return riderId;
    }

    public Status getStatus() {
        return status;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getExpiresAt() {
        return expiresAt;
    }

    public OffsetDateTime getAcceptedAt() {
        return acceptedAt;
    }
}
