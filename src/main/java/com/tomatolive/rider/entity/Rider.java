package com.tomatolive.rider.entity;

import jakarta.persistence.*;

import java.time.Instant;

@Entity
@Table(name = "riders")
public class Rider {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", unique = true)
    private Long userId;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(nullable = false)
    private int capacity;

    @Column(name = "active_orders", nullable = false)
    private int activeOrders;

    @Column(nullable = false)
    private boolean available = true;

    @Column(name = "last_lat")
    private Double lastLat;

    @Column(name = "last_lng")
    private Double lastLng;

    @Column(name = "last_location_at")
    private Instant lastLocationAt;

    @Version
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public Rider() {
    }

    public Rider(Long userId, String name, int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("Rider capacity must be at least 1");
        }
        this.userId = userId;
        this.name = name;
        this.capacity = capacity;
        this.activeOrders = 0;
        this.available = true;
    }

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public boolean hasCapacity() {
        return activeOrders < capacity;
    }

    public boolean isOnline(Instant now, long offlineTimeoutSeconds) {
        if (lastLocationAt == null) {
            return false;
        }
        return !lastLocationAt.plusSeconds(offlineTimeoutSeconds).isBefore(now);
    }

    public Long getId() {
        return id;
    }

    public Long getUserId() {
        return userId;
    }

    public String getName() {
        return name;
    }

    public int getCapacity() {
        return capacity;
    }

    public int getActiveOrders() {
        return activeOrders;
    }

    public void setActiveOrders(int activeOrders) {
        this.activeOrders = activeOrders;
    }

    public boolean isAvailable() {
        return available;
    }

    public void setAvailable(boolean available) {
        this.available = available;
    }

    public Double getLastLat() {
        return lastLat;
    }

    public Double getLastLng() {
        return lastLng;
    }

    public Instant getLastLocationAt() {
        return lastLocationAt;
    }

    public void recordLocation(double lat, double lng, Instant timestamp) {
        this.lastLat = lat;
        this.lastLng = lng;
        this.lastLocationAt = timestamp;
    }

    public Long getVersion() {
        return version;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
