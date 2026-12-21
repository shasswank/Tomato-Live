package com.tomatolive.rider.controller;

import com.tomatolive.rider.dto.LocationUpdateResponse;
import com.tomatolive.rider.dto.UpdateLocationRequest;
import com.tomatolive.rider.service.RiderService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/riders")
public class RiderController {

    private final RiderService riderService;

    public RiderController(RiderService riderService) {
        this.riderService = riderService;
    }

    @PostMapping("/{id}/location")
    public LocationUpdateResponse updateLocation(
            @PathVariable Long id,
            @Valid @RequestBody UpdateLocationRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        Long requesterUserId = Long.parseLong(jwt.getSubject());
        boolean isAdmin = "ADMIN".equals(jwt.getClaimAsString("role"));
        return riderService.updateLocation(id, request.lat(), request.lng(), requesterUserId, isAdmin);
    }
}
