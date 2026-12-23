package com.tomatolive.rider.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record RiderOffersResponse(List<Offer> offers) {

    public record Offer(
            @JsonProperty("offer_id") Long offerId,
            @JsonProperty("order_id") Long orderId
    ) {
    }
}