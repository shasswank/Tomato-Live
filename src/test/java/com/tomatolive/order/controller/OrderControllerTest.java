
package com.tomatolive.order.controller;

import com.tomatolive.auth.config.SecurityConfig;
import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.service.OrderService;
import com.tomatolive.user.entity.Role;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;

import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(OrderController.class)
@Import(SecurityConfig.class)
@TestPropertySource(properties = "app.jwt.secret=test-secret-key-at-least-32-bytes-long-1234")
class OrderControllerTest {

    private static final Long CUSTOMER_ID = 1L;
    private static final Long RESTAURANT_ID = 2L;
    private static final Long ADMIN_ID = 99L;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private OrderService orderService;

    // ---------- CREATE ORDER ----------

    @Test
    void createOrder_requiresAuthentication() throws Exception {
        mockMvc.perform(post("/api/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"total\": 450.00, \"restaurantUserId\": 2}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.path").value("/api/orders"));
    }

    @Test
    void createOrder_forbidsRiderRole() throws Exception {
        mockMvc.perform(post("/api/orders")
                        .with(jwtWithRole("RIDER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"total\": 450.00, \"restaurantUserId\": 2}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.message").value("Access denied"));
    }

    @Test
    void createOrder_returnsCreatedOrderResponse() throws Exception {
        Order order = orderWithId(1L, OrderStatus.PLACED, "450.00");

        when(orderService.createOrder(
                new BigDecimal("450.00"),
                CUSTOMER_ID,
                RESTAURANT_ID,
                null
        )).thenReturn(order);

        mockMvc.perform(post("/api/orders")
                        .with(jwtWithRole("CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"total\": 450.00, \"restaurantUserId\": 2}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.status").value("PLACED"))
                .andExpect(jsonPath("$.total").value(450.00));
    }

    @Test
    void createOrder_forwardsIdempotencyKeyHeader() throws Exception {
        Order order = orderWithId(7L, OrderStatus.PLACED, "450.00");

        when(orderService.createOrder(
                new BigDecimal("450.00"),
                CUSTOMER_ID,
                RESTAURANT_ID,
                "req-abc-123"
        )).thenReturn(order);

        mockMvc.perform(post("/api/orders")
                        .with(jwtWithRole("CUSTOMER"))
                        .header("Idempotency-Key", "req-abc-123")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"total\": 450.00, \"restaurantUserId\": 2}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(7))
                .andExpect(jsonPath("$.status").value("PLACED"))
                .andExpect(jsonPath("$.total").value(450.00));
    }

    @Test
    void createOrder_returnsConflictOnIdempotencyKeyPayloadMismatch() throws Exception {
        when(orderService.createOrder(
                new BigDecimal("500.00"),
                CUSTOMER_ID,
                RESTAURANT_ID,
                "req-abc-123"
        )).thenThrow(new IllegalStateException(
                "Idempotency-Key already used with a different order total"
        ));

        mockMvc.perform(post("/api/orders")
                        .with(jwtWithRole("CUSTOMER"))
                        .header("Idempotency-Key", "req-abc-123")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"total\": 500.00, \"restaurantUserId\": 2}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.message")
                        .value("Idempotency-Key already used with a different order total"));
    }

    @Test
    void createOrder_returnsBadRequestOnInvalidIdempotencyKey() throws Exception {
        String tooLong = "x".repeat(129);

        when(orderService.createOrder(
                new BigDecimal("450.00"),
                CUSTOMER_ID,
                RESTAURANT_ID,
                tooLong
        )).thenThrow(new IllegalArgumentException(
                "Idempotency-Key must not exceed 128 characters"
        ));

        mockMvc.perform(post("/api/orders")
                        .with(jwtWithRole("CUSTOMER"))
                        .header("Idempotency-Key", tooLong)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"total\": 450.00, \"restaurantUserId\": 2}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message")
                        .value("Idempotency-Key must not exceed 128 characters"));
    }

    @Test
    void createOrder_rejectsMissingTotal() throws Exception {
        mockMvc.perform(post("/api/orders")
                        .with(jwtWithRole("CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"restaurantUserId\": 2}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Validation failed"))
                .andExpect(jsonPath("$.details.total").value("total is required"));
    }

    @Test
    void createOrder_rejectsNonPositiveTotal() throws Exception {
        mockMvc.perform(post("/api/orders")
                        .with(jwtWithRole("CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"total\": -10.00, \"restaurantUserId\": 2}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.total")
                        .value("total must be greater than 0"));
    }

    @Test
    void createOrder_rejectsExcessDecimalPrecision() throws Exception {
        mockMvc.perform(post("/api/orders")
                        .with(jwtWithRole("CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"total\": 100.123, \"restaurantUserId\": 2}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.total")
                        .value("total must have at most 8 integer digits and 2 decimal places"));
    }

    // ---------- GET ORDER ----------

    @Test
    void getOrderById_requiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/orders/5"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void getOrderById_returnsOrderResponse() throws Exception {
        Order order = orderWithId(5L, OrderStatus.READY, "320.50");

        when(orderService.getOrderById(
                5L, CUSTOMER_ID, Role.CUSTOMER
        )).thenReturn(order);

        mockMvc.perform(get("/api/orders/5")
                        .with(jwtWithRole("CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(5))
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.total").value(320.50));
    }

    @Test
    void getOrderById_returnsNotFoundErrorResponse() throws Exception {
        when(orderService.getOrderById(
                99L, ADMIN_ID, Role.ADMIN
        )).thenThrow(new ResourceNotFoundException(
                "Order not found with ID: 99"
        ));

        mockMvc.perform(get("/api/orders/99")
                        .with(jwtWithRole("ADMIN")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("Not Found"))
                .andExpect(jsonPath("$.message")
                        .value("Order not found with ID: 99"))
                .andExpect(jsonPath("$.path").value("/api/orders/99"));
    }

    @Test
    void getOrderById_rejectsNonNumericId() throws Exception {
        mockMvc.perform(get("/api/orders/abc")
                        .with(jwtWithRole("CUSTOMER")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.path").value("/api/orders/abc"));
    }

    // ---------- UPDATE ORDER STATUS ----------

    @Test
    void updateOrderStatus_returnsUpdatedOrderResponse() throws Exception {
        Order order = orderWithId(1L, OrderStatus.ACCEPTED, "450.00");

        when(orderService.updateOrderStatus(
                1L,
                OrderStatus.ACCEPTED,
                RESTAURANT_ID,
                Role.RESTAURANT
        )).thenReturn(order);

        mockMvc.perform(post("/api/orders/1/status")
                        .with(jwtWithRole("RESTAURANT"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"ACCEPTED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.total").value(450.00));
    }

    @Test
    void updateOrderStatus_rejectsMissingStatus() throws Exception {
        mockMvc.perform(post("/api/orders/1/status")
                        .with(jwtWithRole("RESTAURANT"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.status").value("status is required"));
    }

    @Test
    void updateOrderStatus_rejectsInvalidEnumValue() throws Exception {
        mockMvc.perform(post("/api/orders/1/status")
                        .with(jwtWithRole("RESTAURANT"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"FLYING\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message")
                        .value("Malformed request body or invalid field value"));
    }

    @Test
    void updateOrderStatus_returnsConflictOnInvalidTransition() throws Exception {
        when(orderService.updateOrderStatus(
                1L,
                OrderStatus.DELIVERED,
                ADMIN_ID,
                Role.ADMIN
        )).thenThrow(new IllegalStateException(
                "Invalid order status transition: PLACED -> DELIVERED"
        ));

        mockMvc.perform(post("/api/orders/1/status")
                        .with(jwtWithRole("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"DELIVERED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("Conflict"))
                .andExpect(jsonPath("$.message")
                        .value("Invalid order status transition: PLACED -> DELIVERED"))
                .andExpect(jsonPath("$.path").value("/api/orders/1/status"));
    }

    @Test
    void updateOrderStatus_returnsConflictOnOptimisticLockFailure() throws Exception {
        when(orderService.updateOrderStatus(
                1L,
                OrderStatus.ACCEPTED,
                RESTAURANT_ID,
                Role.RESTAURANT
        )).thenThrow(new ObjectOptimisticLockingFailureException(Order.class, 1L));

        mockMvc.perform(post("/api/orders/1/status")
                        .with(jwtWithRole("RESTAURANT"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"ACCEPTED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("Conflict"))
                .andExpect(jsonPath("$.message")
                        .value("Resource was modified concurrently. Please retry."))
                .andExpect(jsonPath("$.path").value("/api/orders/1/status"));
    }

    // ---------- TEST HELPERS ----------

    private RequestPostProcessor jwtWithRole(String role) {
        String subject = switch (role) {
            case "CUSTOMER" -> CUSTOMER_ID.toString();
            case "RESTAURANT" -> RESTAURANT_ID.toString();
            default -> ADMIN_ID.toString();
        };

        return jwt()
                .jwt(token -> token
                        .subject(subject)
                        .claim("role", role))
                .authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    private Order orderWithId(Long id, OrderStatus status, String total) {
        Order order = new Order();
        ReflectionTestUtils.setField(order, "id", id);
        order.setStatus(status);
        order.setTotal(new BigDecimal(total));
        return order;
    }
}
