
-- Add order ownership and assignment fields.
-- Existing orders remain intact.

ALTER TABLE orders
    ADD COLUMN IF NOT EXISTS customer_user_id BIGINT,
    ADD COLUMN IF NOT EXISTS restaurant_user_id BIGINT,
    ADD COLUMN IF NOT EXISTS assigned_rider_id BIGINT;
