
package com.tomatolive.order.controller;

import com.tomatolive.order.entity.Order;
import com.tomatolive.order.service.OrderService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;

@RestController
@RequestMapping("/api/orders")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Order createOrder(@RequestBody CreateOrderRequest request) {

        return orderService.createOrder(request.total());
    }

    public record CreateOrderRequest(BigDecimal total) {
    }
}
