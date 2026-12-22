
package com.tomatolive.eval.dto;

import java.util.List;

public record CreateActorsResponse(
        List<RiderActor> riders,
        List<RestaurantActor> restaurants,
        List<CustomerActor> customers
) {

    public record RiderActor(
            Long id,
            String token,
            int capacity
    ) {
    }

    public record RestaurantActor(
            Long id,
            String token
    ) {
    }

    public record CustomerActor(
            Long id,
            String token
    ) {
    }
}
