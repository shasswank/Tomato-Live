CREATE TABLE dispatch_offers (
    id BIGSERIAL PRIMARY KEY,

    order_id BIGINT NOT NULL,
    rider_id BIGINT NOT NULL,

    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',

    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMPTZ NOT NULL,
    accepted_at TIMESTAMPTZ,

    CONSTRAINT fk_dispatch_offer_order
        FOREIGN KEY (order_id)
        REFERENCES orders(id),

    CONSTRAINT fk_dispatch_offer_rider
        FOREIGN KEY (rider_id)
        REFERENCES riders(id),

    CONSTRAINT chk_dispatch_offer_status
        CHECK (status IN (
            'PENDING',
            'ACCEPTED',
            'EXPIRED',
            'REJECTED'
        )),

    CONSTRAINT uq_dispatch_offer_order_rider
        UNIQUE (order_id, rider_id)
);

-- Only one pending offer per order at a time.
CREATE UNIQUE INDEX uq_dispatch_offer_pending_order
    ON dispatch_offers(order_id)
    WHERE status = 'PENDING';

-- Efficient lookup of offers belonging to a rider.
CREATE INDEX idx_dispatch_offers_rider_status
    ON dispatch_offers(rider_id, status);

-- Efficient lookup of expired pending offers.
CREATE INDEX idx_dispatch_offers_pending_expiry
    ON dispatch_offers(expires_at)
    WHERE status = 'PENDING';