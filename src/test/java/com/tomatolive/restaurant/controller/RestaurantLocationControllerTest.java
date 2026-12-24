package com.tomatolive.restaurant.controller;

import com.tomatolive.auth.config.SecurityConfig;
import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.restaurant.entity.RestaurantLocation;
import com.tomatolive.restaurant.service.RestaurantLocationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(RestaurantLocationController.class)
@Import(SecurityConfig.class)
@TestPropertySource(properties = "app.jwt.secret=test-secret-key-at-least-32-bytes-long-1234")
class RestaurantLocationControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private RestaurantLocationService restaurantLocationService;

    @Test
    void updateLocation_allowsOwnerAndRejectsOtherRestaurantAndCustomer() throws Exception {
        when(restaurantLocationService.saveOrUpdateLocation(23L, 26.4499, 80.3319))
                .thenReturn(new RestaurantLocation(23L, 26.4499, 80.3319));

        mockMvc.perform(put("/api/restaurants/23/location")
                        .with(jwtWithRole("23", "RESTAURANT"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 26.4499, \"lng\": 80.3319}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.restaurant_user_id").value(23))
                .andExpect(jsonPath("$.lat").value(26.4499))
                .andExpect(jsonPath("$.lng").value(80.3319));

        mockMvc.perform(put("/api/restaurants/23/location")
                        .with(jwtWithRole("99", "RESTAURANT"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 26.4499, \"lng\": 80.3319}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(put("/api/restaurants/23/location")
                        .with(jwtWithRole("24", "CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 26.4499, \"lng\": 80.3319}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void getLocation_returnsNotFoundWhenMissingAndAllowsAdmin() throws Exception {
        when(restaurantLocationService.getLocation(99L))
                .thenThrow(new ResourceNotFoundException("Pickup location not found for restaurant: 99"));

        mockMvc.perform(get("/api/restaurants/99/location")
                        .with(jwtWithRole("1", "ADMIN")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    private RequestPostProcessor jwtWithRole(String userId, String role) {
        return jwt()
                .jwt(builder -> builder.subject(userId).claim("role", role))
                .authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }
}
