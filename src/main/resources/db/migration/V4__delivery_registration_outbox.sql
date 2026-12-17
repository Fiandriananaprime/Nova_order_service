CREATE TABLE delivery_registration_outbox (
    order_id UUID PRIMARY KEY,
    buyer_id UUID NOT NULL,
    store_id UUID NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    last_error TEXT,
    created_at TIMESTAMPTZ(6) NOT NULL DEFAULT NOW(),
    delivered_at TIMESTAMPTZ(6)
);

CREATE INDEX idx_delivery_registration_outbox_pending
    ON delivery_registration_outbox (delivered_at, created_at);
