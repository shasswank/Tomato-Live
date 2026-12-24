package com.tomatolive.restaurant.controller;

import com.tomatolive.restaurant.dto.RestaurantLocationResponse;
import com.tomatolive.restaurant.dto.UpdateRestaurantLocationRequest;
import com.tomatolive.restaurant.entity.RestaurantLocation;
import com.tomatolive.restaurant.service.RestaurantLocationService;
import jakarta.validation.Valid;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/restaurants")
public class RestaurantLocationController {

    private final RestaurantLocationService restaurantLocationService;

    public RestaurantLocationController(RestaurantLocationService restaurantLocationService) {
        this.restaurantLocationService = restaurantLocationService;
    }

    @PutMapping("/{userId}/location")
    public RestaurantLocationResponse updateLocation(
            @PathVariable Long userId,
            @Valid @RequestBody UpdateRestaurantLocationRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        verifyOwnerOrAdmin(userId, jwt, "You cannot update another restaurant's location");
        RestaurantLocation saved = restaurantLocationService.saveOrUpdateLocation(
                userId,
                request.lat(),
                request.lng()
        );
        return RestaurantLocationResponse.from(saved);
    }

    @GetMapping("/{userId}/location")
    public RestaurantLocationResponse getLocation(
            @PathVariable Long userId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        verifyOwnerOrAdmin(userId, jwt, "You cannot view another restaurant's location");
        RestaurantLocation location = restaurantLocationService.getLocation(userId);
        return RestaurantLocationResponse.from(location);
    }

    private void verifyOwnerOrAdmin(Long targetUserId, Jwt jwt, String deniedMessage) {
        Long requesterUserId = Long.parseLong(jwt.getSubject());
        boolean isAdmin = "ADMIN".equals(jwt.getClaimAsString("role"));
        if (!isAdmin && !requesterUserId.equals(targetUserId)) {
            throw new AccessDeniedException(deniedMessage);
        }
    }
}
