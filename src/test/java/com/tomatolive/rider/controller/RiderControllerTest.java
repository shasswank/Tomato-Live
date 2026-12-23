package com.tomatolive.rider.controller;

import com.tomatolive.auth.config.SecurityConfig;
import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.rider.dto.LocationUpdateResponse;
import com.tomatolive.rider.service.RiderService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.tomatolive.rider.service.RiderOfferService;

import java.time.Instant;

import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(RiderController.class)
@Import(SecurityConfig.class)
@TestPropertySource(properties = "app.jwt.secret=test-secret-key-at-least-32-bytes-long-1234")
class RiderControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private RiderService riderService;

    @MockitoBean
    private RiderOfferService riderOfferService;

    @Test
    void updateLocation_requiresAuthentication() throws Exception {
        mockMvc.perform(post("/api/riders/1/location")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 28.6139, \"lng\": 77.2090}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void updateLocation_forbidsCustomerRole() throws Exception {
        mockMvc.perform(post("/api/riders/1/location")
                        .with(jwtWithRole("10", "CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 28.6139, \"lng\": 77.2090}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void updateLocation_returnsLocationResponseForRider() throws Exception {
        Instant now = Instant.parse("2026-12-21T17:00:00Z");
        when(riderService.updateLocation(1L, 28.6139, 77.2090, 42L, false))
                .thenReturn(new LocationUpdateResponse(1L, 28.6139, 77.2090, true, now));

        mockMvc.perform(post("/api/riders/1/location")
                        .with(jwtWithRole("42", "RIDER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 28.6139, \"lng\": 77.2090}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rider_id").value(1))
                .andExpect(jsonPath("$.lat").value(28.6139))
                .andExpect(jsonPath("$.lng").value(77.2090))
                .andExpect(jsonPath("$.online").value(true));
    }

    @Test
    void updateLocation_rejectsOutOfRangeCoordinates() throws Exception {
        mockMvc.perform(post("/api/riders/1/location")
                        .with(jwtWithRole("42", "RIDER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 95.0, \"lng\": 190.0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.lat").exists())
                .andExpect(jsonPath("$.details.lng").exists());
    }

    @Test
    void updateLocation_returnsNotFoundWhenRiderMissing() throws Exception {
        when(riderService.updateLocation(99L, 28.6, 77.2, 1L, true))
                .thenThrow(new ResourceNotFoundException("Rider not found with ID: 99"));

        mockMvc.perform(post("/api/riders/99/location")
                        .with(jwtWithRole("1", "ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 28.6, \"lng\": 77.2}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void updateLocation_returnsForbiddenOnOwnershipViolation() throws Exception {
        when(riderService.updateLocation(1L, 28.6, 77.2, 99L, false))
                .thenThrow(new AccessDeniedException("You cannot update another rider's location"));

        mockMvc.perform(post("/api/riders/1/location")
                        .with(jwtWithRole("99", "RIDER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 28.6, \"lng\": 77.2}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));
    }

    private RequestPostProcessor jwtWithRole(String userId, String role) {
        return jwt()
                .jwt(builder -> builder.subject(userId).claim("role", role))
                .authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }
}
