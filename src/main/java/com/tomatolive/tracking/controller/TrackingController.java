package com.tomatolive.tracking.controller;

import com.tomatolive.tracking.service.TrackingService;
import com.tomatolive.user.entity.Role;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/orders")
public class TrackingController {

    private final TrackingService trackingService;

    public TrackingController(TrackingService trackingService) {
        this.trackingService = trackingService;
    }

    @GetMapping(value = "/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter trackOrder(
            @PathVariable Long id,
            @AuthenticationPrincipal Jwt jwt
    ) {
        Long requesterUserId = Long.parseLong(jwt.getSubject());
        Role requesterRole = Role.valueOf(jwt.getClaimAsString("role"));
        return trackingService.subscribe(id, requesterUserId, requesterRole);
    }
}
