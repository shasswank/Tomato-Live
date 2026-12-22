
package com.tomatolive.order.dto;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;

public record CreateOrderRequest(

        @NotNull(message = "total is required")
        @Positive(message = "total must be greater than 0")
        @Digits(
                integer = 8,
                fraction = 2,
                message = "total must have at most 8 integer digits and 2 decimal places"
        )
        BigDecimal total,

        @NotNull(message = "restaurantUserId is required")
        @Positive(message = "restaurantUserId must be greater than 0")
        Long restaurantUserId

) {
}
