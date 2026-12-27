-- Phase 05: persistent payment webhook evidence and replay protection.
-- orders.paid_at remains the single authoritative payment indicator for order transitions.
-- Raw signature headers and webhook secrets are never stored.

CREATE TABLE payment_events (
    id                UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    provider_event_id VARCHAR(128) NOT NULL,
    order_id          UUID NOT NULL REFERENCES orders (id),
    event_type        VARCHAR(64) NOT NULL,
    amount            NUMERIC(14, 2) NOT NULL,
    payload_hash      CHAR(64) NOT NULL,
    processed_at      TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_payment_events_provider_event_id UNIQUE (provider_event_id),
    CONSTRAINT chk_pe_event_type CHECK (event_type = 'payment.succeeded'),
    CONSTRAINT chk_pe_provider_event_nonempty CHECK (length(btrim(provider_event_id)) > 0),
    CONSTRAINT chk_pe_amount_positive CHECK (amount > 0),
    CONSTRAINT chk_pe_payload_hash_len CHECK (length(payload_hash) = 64)
);

-- Guarantees at most one successful payment effect per order while keeping the table extensible.
CREATE UNIQUE INDEX uq_payment_events_one_success_per_order
    ON payment_events (order_id)
    WHERE event_type = 'payment.succeeded';

CREATE INDEX idx_payment_events_order_id ON payment_events (order_id);
