
package com.tomatolive.order.controller;

import com.tomatolive.order.dto.CreateOrderRequest;
import com.tomatolive.order.dto.OrderResponse;
import com.tomatolive.order.dto.UpdateOrderStatusRequest;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.service.OrderService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import com.tomatolive.user.entity.Role;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;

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
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey
    ) {
        Order order = orderService.createOrder(request.total(), idempotencyKey);
        return OrderResponse.from(order);
    }

    @GetMapping("/{id}")
    public OrderResponse getOrderById(@PathVariable Long id) {
        Order order = orderService.getOrderById(id);
        return OrderResponse.from(order);
    }

    @PostMapping("/{id}/status")
    public OrderResponse updateOrderStatus(
            @PathVariable Long id,
            @Valid @RequestBody UpdateOrderStatusRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        Role requesterRole = Role.valueOf(jwt.getClaimAsString("role"));

        Order order = orderService.updateOrderStatus(
                id,
                request.status(),
                requesterRole
        );

        return OrderResponse.from(order);
    }
}
