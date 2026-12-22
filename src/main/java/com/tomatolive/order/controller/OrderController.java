
package com.tomatolive.order.controller;

import com.tomatolive.order.dto.CreateOrderRequest;
import com.tomatolive.order.dto.OrderResponse;
import com.tomatolive.order.dto.UpdateOrderStatusRequest;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.service.OrderService;
import com.tomatolive.user.entity.Role;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/orders")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public OrderResponse createOrder(
            @Valid @RequestBody CreateOrderRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false)
            String idempotencyKey,
            @AuthenticationPrincipal Jwt jwt
    ) {
        Long customerUserId = Long.parseLong(jwt.getSubject());

        Order order = orderService.createOrder(
                request.total(),
                customerUserId,
                request.restaurantUserId(),
                idempotencyKey
        );

        return OrderResponse.from(order);
    }

    @GetMapping("/{id}")
    public OrderResponse getOrderById(
            @PathVariable Long id,
            @AuthenticationPrincipal Jwt jwt
    ) {
        Long requesterUserId = Long.parseLong(jwt.getSubject());
        Role requesterRole = Role.valueOf(jwt.getClaimAsString("role"));

        Order order = orderService.getOrderById(
                id,
                requesterUserId,
                requesterRole
        );

        return OrderResponse.from(order);
    }

    @PostMapping("/{id}/status")
    public OrderResponse updateOrderStatus(
            @PathVariable Long id,
            @Valid @RequestBody UpdateOrderStatusRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        Long requesterUserId = Long.parseLong(jwt.getSubject());
        Role requesterRole = Role.valueOf(jwt.getClaimAsString("role"));

        Order order = orderService.updateOrderStatus(
                id,
                request.status(),
                requesterUserId,
                requesterRole
        );

        return OrderResponse.from(order);
    }
}
