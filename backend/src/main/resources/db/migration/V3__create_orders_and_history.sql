-- Phase 04: orders, immutable status history, and customer-scoped idempotency records.
-- Dispatch jobs, offers, and assignments are intentionally deferred to Phase 07.
-- Payment events are added separately in Phase 05 (V4).

CREATE TABLE orders (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    customer_id         UUID NOT NULL,
    restaurant_id       UUID NOT NULL,
    assigned_rider_id   UUID NULL,
    status              VARCHAR(16) NOT NULL,
    total               NUMERIC(14, 2) NOT NULL,
    paid_at             TIMESTAMPTZ NULL,
    pickup_latitude     DOUBLE PRECISION NOT NULL,
    pickup_longitude    DOUBLE PRECISION NOT NULL,
    delivery_latitude   DOUBLE PRECISION NOT NULL,
    delivery_longitude  DOUBLE PRECISION NOT NULL,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    accepted_at         TIMESTAMPTZ NULL,
    ready_at            TIMESTAMPTZ NULL,
    picked_up_at        TIMESTAMPTZ NULL,
    delivered_at        TIMESTAMPTZ NULL,
    cancelled_at        TIMESTAMPTZ NULL,
    cancellation_reason VARCHAR(255) NULL,
    version             BIGINT NOT NULL DEFAULT 1,
    CONSTRAINT fk_orders_customer FOREIGN KEY (customer_id) REFERENCES customer_profiles (actor_id),
    CONSTRAINT fk_orders_restaurant FOREIGN KEY (restaurant_id) REFERENCES restaurant_profiles (actor_id),
    CONSTRAINT fk_orders_assigned_rider FOREIGN KEY (assigned_rider_id) REFERENCES rider_profiles (actor_id),
    CONSTRAINT chk_orders_status CHECK (status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')),
    CONSTRAINT chk_orders_total_positive CHECK (total > 0),
    CONSTRAINT chk_orders_version_positive CHECK (version >= 1),
    CONSTRAINT chk_orders_pickup_lat CHECK (pickup_latitude BETWEEN -90 AND 90),
    CONSTRAINT chk_orders_pickup_lng CHECK (pickup_longitude BETWEEN -180 AND 180),
    CONSTRAINT chk_orders_delivery_lat CHECK (delivery_latitude BETWEEN -90 AND 90),
    CONSTRAINT chk_orders_delivery_lng CHECK (delivery_longitude BETWEEN -180 AND 180),
    CONSTRAINT chk_orders_accepted_paid CHECK (
        (status NOT IN ('ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED'))
        OR (paid_at IS NOT NULL AND accepted_at IS NOT NULL)
    ),
    CONSTRAINT chk_orders_picked_up_consistency CHECK (
        (status NOT IN ('PICKED_UP', 'DELIVERED'))
        OR (assigned_rider_id IS NOT NULL AND picked_up_at IS NOT NULL)
    ),
    CONSTRAINT chk_orders_delivered_consistency CHECK (
        (status <> 'DELIVERED')
        OR (delivered_at IS NOT NULL AND picked_up_at IS NOT NULL AND assigned_rider_id IS NOT NULL)
    ),
    CONSTRAINT chk_orders_cancelled_consistency CHECK (
        (status <> 'CANCELLED')
        OR (cancelled_at IS NOT NULL)
    )
);

CREATE INDEX idx_orders_customer_created ON orders (customer_id, created_at DESC, id DESC);
CREATE INDEX idx_orders_restaurant_created ON orders (restaurant_id, created_at DESC, id DESC);
CREATE INDEX idx_orders_rider_active ON orders (assigned_rider_id, status)
    WHERE assigned_rider_id IS NOT NULL AND status IN ('READY', 'PICKED_UP');
CREATE INDEX idx_orders_rider_created ON orders (assigned_rider_id, created_at DESC, id DESC)
    WHERE assigned_rider_id IS NOT NULL;
CREATE INDEX idx_orders_status_created ON orders (status, created_at DESC, id DESC);
CREATE INDEX idx_orders_ready_unassigned ON orders (ready_at ASC, id ASC)
    WHERE status = 'READY' AND assigned_rider_id IS NULL;

CREATE TABLE order_status_history (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id            UUID NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    previous_status     VARCHAR(16) NULL,
    new_status          VARCHAR(16) NOT NULL,
    changed_by_actor_id UUID NULL REFERENCES actors (id),
    reason              VARCHAR(255) NULL,
    order_version       BIGINT NOT NULL,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_osh_prev_status CHECK (
        previous_status IS NULL
        OR previous_status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')
    ),
    CONSTRAINT chk_osh_new_status CHECK (
        new_status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')
    ),
    CONSTRAINT chk_osh_version_positive CHECK (order_version >= 1),
    CONSTRAINT uq_osh_order_version UNIQUE (order_id, order_version)
);

CREATE INDEX idx_osh_order_version ON order_status_history (order_id, order_version ASC);

CREATE TABLE order_idempotency (
    customer_id     UUID NOT NULL REFERENCES customer_profiles (actor_id),
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash    CHAR(64) NOT NULL,
    order_id        UUID NULL REFERENCES orders (id),
    response_status INTEGER NULL,
    response_body   JSONB NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (customer_id, idempotency_key),
    CONSTRAINT chk_oidemp_key_nonempty CHECK (length(btrim(idempotency_key)) > 0),
    CONSTRAINT chk_oidemp_hash_len CHECK (length(request_hash) = 64)
);
