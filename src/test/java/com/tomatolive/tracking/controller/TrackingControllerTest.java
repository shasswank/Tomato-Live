package com.tomatolive.tracking.controller;

import com.tomatolive.auth.config.SecurityConfig;
import com.tomatolive.tracking.service.TrackingService;
import com.tomatolive.user.entity.Role;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(TrackingController.class)
@Import(SecurityConfig.class)
@TestPropertySource(properties = "app.jwt.secret=test-secret-key-at-least-32-bytes-long-1234")
class TrackingControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private TrackingService trackingService;

    @Test
    void trackOrder_requiresAuthAndForbidsRiderRole() throws Exception {
        mockMvc.perform(get("/api/orders/21/track"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/orders/21/track")
                        .with(jwtWithRole("21", "RIDER")))
                .andExpect(status().isForbidden());
    }

    @Test
    void trackOrder_returnsForbiddenWhenCustomerDoesNotOwnOrder() throws Exception {
        when(trackingService.subscribe(21L, 99L, Role.CUSTOMER))
                .thenThrow(new AccessDeniedException("Access denied"));

        mockMvc.perform(get("/api/orders/21/track")
                        .with(jwtWithRole("99", "CUSTOMER")))
                .andExpect(status().isForbidden());
    }

    @Test
    void trackOrder_opensSseStreamForOwningCustomer() throws Exception {
        SseEmitter emitter = new SseEmitter(5000L);
        when(trackingService.subscribe(21L, 24L, Role.CUSTOMER)).thenReturn(emitter);

        mockMvc.perform(get("/api/orders/21/track")
                        .with(jwtWithRole("24", "CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted());

        emitter.complete();
    }

    private RequestPostProcessor jwtWithRole(String userId, String role) {
        return jwt()
                .jwt(builder -> builder.subject(userId).claim("role", role))
                .authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }
}
