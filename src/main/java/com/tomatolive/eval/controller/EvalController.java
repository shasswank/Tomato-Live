package com.tomatolive.eval.controller;

import com.tomatolive.eval.dto.CreateActorsRequest;
import com.tomatolive.eval.dto.CreateActorsResponse;
import com.tomatolive.eval.service.ActorCreationService;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/eval")
@ConditionalOnProperty(
        prefix = "app.eval",
        name = "enabled",
        havingValue = "true"
)
public class EvalController {

    private final ActorCreationService actorCreationService;

    public EvalController(ActorCreationService actorCreationService) {
        this.actorCreationService = actorCreationService;
    }

    @PostMapping("/actors")
    @ResponseStatus(HttpStatus.CREATED)
    public CreateActorsResponse createActors(
            @Valid @RequestBody CreateActorsRequest request
    ) {
        return actorCreationService.createActors(request);
    }
}