-- Store the pickup location for each restaurant.
-- Orders reference restaurants through restaurant_user_id.

CREATE TABLE restaurant_locations (
    user_id BIGINT PRIMARY KEY,
    latitude DOUBLE PRECISION NOT NULL,
    longitude DOUBLE PRECISION NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT fk_restaurant_locations_user
        FOREIGN KEY (user_id)
        REFERENCES users(id)
        ON DELETE CASCADE,

    CONSTRAINT chk_restaurant_latitude
        CHECK (latitude BETWEEN -90 AND 90),

    CONSTRAINT chk_restaurant_longitude
        CHECK (longitude BETWEEN -180 AND 180)
);