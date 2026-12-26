package com.tomatolive.rider.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.util.List;

public record RiderAcceptedOffersResponse(
        @JsonProperty("accepted_offers") List<AcceptedOffer> acceptedOffers
) {
    public record AcceptedOffer(
            @JsonProperty("offer_id") Long offerId,
            @JsonProperty("order_id") Long orderId,
            @JsonProperty("order_status") String orderStatus,
            BigDecimal total
    ) {
    }
}
