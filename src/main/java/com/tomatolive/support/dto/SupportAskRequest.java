package com.tomatolive.support.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record SupportAskRequest(
        @NotNull Long orderId,
        @NotBlank @Size(max = 1000) String question
) {
}
