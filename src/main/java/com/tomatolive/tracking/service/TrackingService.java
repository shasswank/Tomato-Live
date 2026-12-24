package com.tomatolive.tracking.service;

import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.order.service.OrderService;
import com.tomatolive.restaurant.entity.RestaurantLocation;
import com.tomatolive.restaurant.repository.RestaurantLocationRepository;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.rider.service.RiderLocationStore;
import com.tomatolive.tracking.dto.OrderTrackingEvent;
import com.tomatolive.user.entity.Role;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

@Service
public class TrackingService {

    private static final Logger log = LoggerFactory.getLogger(TrackingService.class);

    static final long DEFAULT_EMITTER_TIMEOUT_MS = 300_000L; // 5 minutes
    private static final String EVENT_NAME = "tracking";
    private static final Set<OrderStatus> ACTIVE_RIDER_STATUSES =
            Set.of(OrderStatus.READY, OrderStatus.PICKED_UP);

    private final OrderService orderService;
    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final RiderLocationStore riderLocationStore;
    private final RestaurantLocationRepository restaurantLocationRepository;
    private final EtaCalculator etaCalculator;

    private final ConcurrentHashMap<Long, Set<SseEmitter>> emittersByOrder = new ConcurrentHashMap<>();

    public TrackingService(
            OrderService orderService,
            OrderRepository orderRepository,
            RiderRepository riderRepository,
            RiderLocationStore riderLocationStore,
            RestaurantLocationRepository restaurantLocationRepository,
            EtaCalculator etaCalculator
    ) {
        this.orderService = orderService;
        this.orderRepository = orderRepository;
        this.riderRepository = riderRepository;
        this.riderLocationStore = riderLocationStore;
        this.restaurantLocationRepository = restaurantLocationRepository;
        this.etaCalculator = etaCalculator;
    }

    public SseEmitter subscribe(Long orderId, Long requesterUserId, Role requesterRole) {
        // Authorize and load the initial snapshot before opening an SSE stream.
        OrderTrackingEvent initial = getSnapshot(orderId, requesterUserId, requesterRole);

        SseEmitter emitter = new SseEmitter(DEFAULT_EMITTER_TIMEOUT_MS);
        registerEmitter(orderId, emitter);

        boolean sent = sendEvent(orderId, emitter, initial);
        if (sent && isTerminal(initial.status())) {
            completeEmitter(orderId, emitter);
        }
        return emitter;
    }

    @Transactional(readOnly = true)
    public OrderTrackingEvent getSnapshot(Long orderId, Long requesterUserId, Role requesterRole) {
        Order order = orderService.getOrderById(orderId, requesterUserId, requesterRole);
        return buildEvent(order, null, null, null);
    }

    @Transactional(readOnly = true)
    public void publishOrderUpdate(Long orderId) {
        Set<SseEmitter> emitters = emittersByOrder.get(orderId);
        if (emitters == null || emitters.isEmpty()) {
            return;
        }

        Order order = orderRepository.findById(orderId).orElse(null);
        if (order == null) {
            completeAll(orderId);
            return;
        }

        OrderTrackingEvent event = buildEvent(order, null, null, null);
        broadcast(orderId, event);
    }

    @Transactional(readOnly = true)
    public void publishRiderLocationUpdate(Long riderId, double lat, double lng, Instant timestamp) {
        if (emittersByOrder.isEmpty()) {
            return;
        }

        List<Order> activeOrders =
                orderRepository.findByAssignedRiderIdAndStatusIn(riderId, ACTIVE_RIDER_STATUSES);

        for (Order order : activeOrders) {
            Set<SseEmitter> emitters = emittersByOrder.get(order.getId());
            if (emitters == null || emitters.isEmpty()) {
                continue;
            }
            OrderTrackingEvent event = buildEvent(order, lat, lng, timestamp);
            broadcast(order.getId(), event);
        }
    }

    int getSubscriberCount(Long orderId) {
        Set<SseEmitter> emitters = emittersByOrder.get(orderId);
        return emitters == null ? 0 : emitters.size();
    }

    private OrderTrackingEvent buildEvent(
            Order order,
            Double overrideLat,
            Double overrideLng,
            Instant overrideTime
    ) {
        Long riderId = order.getAssignedRiderId();
        Double riderLat = overrideLat;
        Double riderLng = overrideLng;
        Boolean riderOnline = null;
        Double distanceKm = null;
        Integer etaMinutes = null;
        Instant updatedAt = overrideTime != null ? overrideTime : order.getUpdatedAt();

        if (riderId != null) {
            riderOnline = overrideLat != null || riderLocationStore.isOnline(riderId);
            if (riderLat == null || riderLng == null) {
                Rider rider = riderRepository.findById(riderId).orElse(null);
                if (rider != null) {
                    riderLat = rider.getLastLat();
                    riderLng = rider.getLastLng();
                    if (rider.getLastLocationAt() != null
                            && (updatedAt == null || rider.getLastLocationAt().isAfter(updatedAt))) {
                        updatedAt = rider.getLastLocationAt();
                    }
                }
            }

            // Compute real ETA to restaurant pickup when order is READY and coordinates exist.
            // After PICKED_UP, delivery coordinates are not yet stored, so ETA stays null
            // rather than inventing an estimate.
            if (order.getStatus() == OrderStatus.READY
                    && riderLat != null
                    && riderLng != null
                    && order.getRestaurantUserId() != null) {
                RestaurantLocation restaurantLocation =
                        restaurantLocationRepository.findById(order.getRestaurantUserId()).orElse(null);
                if (restaurantLocation != null) {
                    distanceKm = etaCalculator.distanceKm(
                            riderLat,
                            riderLng,
                            restaurantLocation.getLatitude(),
                            restaurantLocation.getLongitude()
                    );
                    etaMinutes = etaCalculator.estimateMinutes(distanceKm);
                }
            }
        }

        if (updatedAt == null) {
            updatedAt = Instant.now();
        }

        return new OrderTrackingEvent(
                order.getId(),
                order.getStatus(),
                riderId,
                riderLat,
                riderLng,
                riderOnline,
                distanceKm,
                etaMinutes,
                updatedAt
        );
    }

    private void registerEmitter(Long orderId, SseEmitter emitter) {
        emittersByOrder
                .computeIfAbsent(orderId, key -> new CopyOnWriteArraySet<>())
                .add(emitter);

        emitter.onCompletion(() -> removeEmitter(orderId, emitter));
        emitter.onTimeout(() -> {
            removeEmitter(orderId, emitter);
            emitter.complete();
        });
        emitter.onError(ex -> {
            log.debug("SSE emitter error for order {}: {}", orderId, ex.getMessage());
            removeEmitter(orderId, emitter);
        });
    }

    private void broadcast(Long orderId, OrderTrackingEvent event) {
        Set<SseEmitter> emitters = emittersByOrder.get(orderId);
        if (emitters == null || emitters.isEmpty()) {
            return;
        }

        boolean terminal = isTerminal(event.status());
        for (SseEmitter emitter : emitters) {
            boolean sent = sendEvent(orderId, emitter, event);
            if (sent && terminal) {
                completeEmitter(orderId, emitter);
            }
        }
    }

    private boolean sendEvent(Long orderId, SseEmitter emitter, OrderTrackingEvent event) {
        try {
            emitter.send(SseEmitter.event().name(EVENT_NAME).data(event));
            return true;
        } catch (IOException | IllegalStateException ex) {
            log.debug("Closing unreachable SSE emitter for order {}: {}", orderId, ex.getMessage());
            removeEmitter(orderId, emitter);
            try {
                emitter.complete();
            } catch (IllegalStateException ignored) {
                // Already completed.
            }
            return false;
        }
    }

    private void completeAll(Long orderId) {
        Set<SseEmitter> emitters = emittersByOrder.remove(orderId);
        if (emitters == null) {
            return;
        }
        for (SseEmitter emitter : emitters) {
            try {
                emitter.complete();
            } catch (IllegalStateException ignored) {
                // Already completed.
            }
        }
    }

    private void completeEmitter(Long orderId, SseEmitter emitter) {
        removeEmitter(orderId, emitter);
        try {
            emitter.complete();
        } catch (IllegalStateException ignored) {
            // Already completed.
        }
    }

    private void removeEmitter(Long orderId, SseEmitter emitter) {
        emittersByOrder.computeIfPresent(orderId, (key, emitters) -> {
            emitters.remove(emitter);
            return emitters.isEmpty() ? null : emitters;
        });
    }

    private boolean isTerminal(OrderStatus status) {
        return status == OrderStatus.DELIVERED || status == OrderStatus.CANCELLED;
    }
}
