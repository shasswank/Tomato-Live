package com.tomatolive.support.service;

import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.entity.PaymentStatus;
import com.tomatolive.tracking.dto.OrderTrackingEvent;
import org.springframework.stereotype.Component;

@Component
public class SupportDelayClassifier {

    public SupportDelayReason classify(Order order, OrderTrackingEvent tracking) {
        if (order.getStatus() == OrderStatus.CANCELLED) {
            return SupportDelayReason.ORDER_CANCELLED;
        }
        if (order.getStatus() == OrderStatus.DELIVERED) {
            return SupportDelayReason.NO_DELAY;
        }
        if (order.getPaymentStatus() == PaymentStatus.PENDING) {
            return SupportDelayReason.PAYMENT_PENDING;
        }
        if (order.getPaymentStatus() == PaymentStatus.FAILED) {
            return SupportDelayReason.PAYMENT_FAILED;
        }

        return switch (order.getStatus()) {
            case PLACED -> SupportDelayReason.RESTAURANT_ACCEPTANCE_PENDING;
            case ACCEPTED -> SupportDelayReason.RESTAURANT_PREPARATION;
            case READY -> {
                if (order.getAssignedRiderId() == null) {
                    yield SupportDelayReason.RIDER_ASSIGNMENT_PENDING;
                }
                if (tracking == null || Boolean.FALSE.equals(tracking.riderOnline())) {
                    yield SupportDelayReason.RIDER_OFFLINE;
                }
                yield SupportDelayReason.RIDER_EN_ROUTE_TO_PICKUP;
            }
            case PICKED_UP -> SupportDelayReason.DELIVERY_IN_PROGRESS;
            case DELIVERED -> SupportDelayReason.NO_DELAY;
            case CANCELLED -> SupportDelayReason.ORDER_CANCELLED;
        };
    }
}
