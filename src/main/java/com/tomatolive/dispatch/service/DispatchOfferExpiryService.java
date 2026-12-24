
package com.tomatolive.dispatch.service;

import com.tomatolive.dispatch.entity.DispatchOffer;
import com.tomatolive.dispatch.repository.DispatchOfferRepository;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.repository.OrderRepository;
import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

@Service
public class DispatchOfferExpiryService {

    private static final Logger log =
            LoggerFactory.getLogger(DispatchOfferExpiryService.class);

    private final DispatchOfferRepository dispatchOfferRepository;
    private final OrderRepository orderRepository;
    private final DispatchService dispatchService;
    private final EntityManager entityManager;
    private final TransactionTemplate transactionTemplate;

    public DispatchOfferExpiryService(
            DispatchOfferRepository dispatchOfferRepository,
            OrderRepository orderRepository,
            DispatchService dispatchService,
            EntityManager entityManager,
            PlatformTransactionManager transactionManager
    ) {
        this.dispatchOfferRepository = dispatchOfferRepository;
        this.orderRepository = orderRepository;
        this.dispatchService = dispatchService;
        this.entityManager = entityManager;
        this.transactionTemplate =
                new TransactionTemplate(transactionManager);
    }

    @Scheduled(
            fixedDelayString =
                    "${app.dispatch.offer-expiry-poll-interval-ms:1000}"
    )
    public void processExpiredOffers() {

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        List<Long> expiredOfferIds =
                dispatchOfferRepository.findByStatusAndExpiresAtBefore(
                                DispatchOffer.Status.PENDING,
                                now
                        )
                        .stream()
                        .map(DispatchOffer::getId)
                        .toList();

        for (Long offerId : expiredOfferIds) {
            Long orderId = null;
            try {
                // Commit EXPIRED state first so a dispatch failure cannot roll it back
                // and cause an infinite retry loop.
                orderId = transactionTemplate.execute(
                        status -> expireOffer(offerId)
                );
            } catch (Exception exception) {
                log.error(
                        "Failed to expire dispatch offer {}",
                        offerId,
                        exception
                );
            }

            if (orderId != null) {
                try {
                    dispatchService.createNextOffer(orderId);
                } catch (Exception exception) {
                    log.error(
                            "Offer {} expired for order {}, but creating the next offer failed",
                            offerId,
                            orderId,
                            exception
                    );
                }
            }
        }
    }

    private Long expireOffer(Long offerId) {

        DispatchOffer offer = dispatchOfferRepository.findById(offerId)
                .orElse(null);

        if (offer == null) {
            return null;
        }

        Long orderId = offer.getOrderId();

        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() ->
                        new IllegalStateException(
                                "Order not found for dispatch offer: " + offerId
                        )
                );

        // Refresh after acquiring the order lock to avoid using stale
        // offer state if a rider accepted while this task was waiting.
        entityManager.refresh(offer);

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        if (offer.getStatus() != DispatchOffer.Status.PENDING) {
            return null;
        }

        if (offer.getExpiresAt().isAfter(now)) {
            return null;
        }

        offer.expire();
        dispatchOfferRepository.saveAndFlush(offer);

        log.info(
                "Dispatch offer {} expired for order {} and rider {}",
                offerId,
                orderId,
                offer.getRiderId()
        );

        return orderId;
    }
}
