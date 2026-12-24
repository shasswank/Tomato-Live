package com.tomatolive.support.controller;

import com.tomatolive.support.dto.SupportAskRequest;
import com.tomatolive.support.dto.SupportAskResponse;
import com.tomatolive.support.service.SupportAiService;
import com.tomatolive.user.entity.Role;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/support")
public class SupportAiController {

    private final SupportAiService supportAiService;

    public SupportAiController(SupportAiService supportAiService) {
        this.supportAiService = supportAiService;
    }

    @PostMapping("/ask")
    public SupportAskResponse ask(
            @Valid @RequestBody SupportAskRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        Long requesterUserId = Long.parseLong(jwt.getSubject());
        Role requesterRole = Role.valueOf(jwt.getClaimAsString("role"));
        return supportAiService.ask(
                request.orderId(),
                request.question(),
                requesterUserId,
                requesterRole
        );
    }
}
