
package com.tomatolive.rider.controller;

import com.tomatolive.rider.dto.LocationUpdateResponse;
import com.tomatolive.rider.dto.RiderHeartbeatResponse;
import com.tomatolive.rider.dto.RiderOffersResponse;
import com.tomatolive.rider.dto.RiderAcceptedOffersResponse;
import com.tomatolive.rider.dto.UpdateLocationRequest;
import com.tomatolive.rider.service.RiderOfferService;
import com.tomatolive.rider.service.RiderService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/riders")
public class RiderController {

    private final RiderService riderService;
    private final RiderOfferService riderOfferService;

    public RiderController(
            RiderService riderService,
            RiderOfferService riderOfferService
    ) {
        this.riderService = riderService;
        this.riderOfferService = riderOfferService;
    }

    @PostMapping("/{id}/location")
    public LocationUpdateResponse updateLocation(
            @PathVariable Long id,
            @Valid @RequestBody UpdateLocationRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        Long requesterUserId = Long.parseLong(jwt.getSubject());
        boolean isAdmin = "ADMIN".equals(jwt.getClaimAsString("role"));

        return riderService.updateLocation(
                id,
                request.lat(),
                request.lng(),
                requesterUserId,
                isAdmin
        );
    }

    @PostMapping("/{id}/heartbeat")
    public RiderHeartbeatResponse heartbeat(
            @PathVariable Long id,
            @AuthenticationPrincipal Jwt jwt
    ) {
        Long requesterUserId = Long.parseLong(jwt.getSubject());
        boolean isAdmin = "ADMIN".equals(jwt.getClaimAsString("role"));

        return riderService.heartbeat(
                id,
                requesterUserId,
                isAdmin
        );
    }

    @GetMapping("/{id}/offers")
    public RiderOffersResponse getOffers(
            @PathVariable Long id,
            @AuthenticationPrincipal Jwt jwt
    ) {
        Long requesterUserId = Long.parseLong(jwt.getSubject());
        boolean isAdmin = "ADMIN".equals(jwt.getClaimAsString("role"));

        return riderOfferService.getActiveOffers(
                id,
                requesterUserId,
                isAdmin
        );
    }

    @PostMapping("/{id}/offers/{offerId}/accept")
    public RiderAcceptedOffersResponse acceptOffer(
            @PathVariable Long id,
            @PathVariable Long offerId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        Long requesterUserId = Long.parseLong(jwt.getSubject());
        boolean isAdmin = "ADMIN".equals(jwt.getClaimAsString("role"));

        return riderOfferService.acceptOffer(
                id,
                offerId,
                requesterUserId,
                isAdmin
        );
    }
}
