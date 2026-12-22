
package com.tomatolive.eval.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record CreateActorsRequest(

        @NotNull
        @Min(0)
        Integer riders,

        @NotNull
        @Min(0)
        Integer restaurants,

        @NotNull
        @Min(0)
        Integer customers,

        @NotNull
        @Valid
        NearLocation near,

        @NotNull
        @Min(1)
        @JsonProperty("rider_capacity")
        Integer riderCapacity

) {

    public record NearLocation(

            @NotNull
            @DecimalMin("-90.0")
            @DecimalMax("90.0")
            Double lat,

            @NotNull
            @DecimalMin("-180.0")
            @DecimalMax("180.0")
            Double lng

    ) {
    }
}
