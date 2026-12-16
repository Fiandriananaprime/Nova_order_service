ALTER TYPE order_status ADD VALUE 'out_of_delivery';

ALTER TABLE order_items
    ADD COLUMN store_id UUID;

CREATE INDEX idx_order_items_store_order
    ON order_items (store_id, order_id);

CREATE TABLE checkout_idempotency (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    buyer_id UUID NOT NULL,
    idempotency_key UUID NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    order_ids TEXT NOT NULL,
    created_at TIMESTAMPTZ(6) NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_checkout_idempotency_buyer_key UNIQUE (buyer_id, idempotency_key)
);
