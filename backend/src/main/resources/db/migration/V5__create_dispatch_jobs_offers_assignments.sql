-- Phase 07: durable SQL dispatch queue, timed rider offers, and unique rider assignments.
-- Enforces one PENDING offer per order, one ACCEPTED offer per order, and one assignment per order.
-- Global lock order for multi-row business transactions: order -> job -> rider -> offer -> assignment.

CREATE TABLE dispatch_jobs (
    order_id        UUID PRIMARY KEY REFERENCES orders (id) ON DELETE CASCADE,
    status          VARCHAR(24) NOT NULL,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    claim_token     UUID NULL,
    lease_until     TIMESTAMPTZ NULL,
    attempt_count   INTEGER NOT NULL DEFAULT 0,
    dispatch_round  INTEGER NOT NULL DEFAULT 1,
    last_error_code VARCHAR(64) NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_dj_status CHECK (status IN ('PENDING', 'PROCESSING', 'WAITING_OFFER', 'COMPLETED', 'CANCELLED')),
    CONSTRAINT chk_dj_attempt_nonneg CHECK (attempt_count >= 0),
    CONSTRAINT chk_dj_round_positive CHECK (dispatch_round >= 1)
);

CREATE INDEX idx_dispatch_jobs_due
    ON dispatch_jobs (next_attempt_at ASC, order_id ASC)
    WHERE status IN ('PENDING', 'WAITING_OFFER');

CREATE INDEX idx_dispatch_jobs_expired_lease
    ON dispatch_jobs (lease_until ASC, order_id ASC)
    WHERE status = 'PROCESSING';

CREATE TABLE rider_offers (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id        UUID NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    rider_id        UUID NOT NULL REFERENCES rider_profiles (actor_id),
    status          VARCHAR(16) NOT NULL,
    dispatch_round  INTEGER NOT NULL,
    offered_at      TIMESTAMPTZ NOT NULL,
    expires_at      TIMESTAMPTZ NOT NULL,
    accepted_at     TIMESTAMPTZ NULL,
    expired_at      TIMESTAMPTZ NULL,
    cancelled_at    TIMESTAMPTZ NULL,
    distance_meters DOUBLE PRECISION NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_ro_status CHECK (status IN ('PENDING', 'ACCEPTED', 'EXPIRED', 'CANCELLED')),
    CONSTRAINT chk_ro_round_positive CHECK (dispatch_round >= 1),
    CONSTRAINT chk_ro_expiry_after_offer CHECK (expires_at > offered_at),
    CONSTRAINT uq_rider_offers_id_order_rider UNIQUE (id, order_id, rider_id)
);

-- At most one active PENDING offer per order (no time-dependent functions in predicate).
CREATE UNIQUE INDEX uq_pending_offer_per_order
    ON rider_offers (order_id)
    WHERE status = 'PENDING';

-- At most one ACCEPTED offer per order.
CREATE UNIQUE INDEX uq_accepted_offer_per_order
    ON rider_offers (order_id)
    WHERE status = 'ACCEPTED';

CREATE INDEX idx_rider_offers_rider_pending
    ON rider_offers (rider_id, expires_at ASC, offered_at ASC)
    WHERE status = 'PENDING';

CREATE INDEX idx_rider_offers_pending_expiry
    ON rider_offers (expires_at ASC, id ASC)
    WHERE status = 'PENDING';

CREATE INDEX idx_rider_offers_order_round_rider
    ON rider_offers (order_id, dispatch_round, rider_id);

CREATE INDEX idx_rider_offers_order_created
    ON rider_offers (order_id, created_at ASC);

CREATE TABLE rider_assignments (
    order_id       UUID PRIMARY KEY REFERENCES orders (id),
    rider_id       UUID NOT NULL REFERENCES rider_profiles (actor_id),
    offer_id       UUID NOT NULL UNIQUE,
    assigned_at    TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    released_at    TIMESTAMPTZ NULL,
    release_reason VARCHAR(32) NULL,
    CONSTRAINT chk_ra_release_reason CHECK (
        release_reason IS NULL OR release_reason IN ('DELIVERED', 'CANCELLED')
    ),
    CONSTRAINT fk_assignment_offer_match FOREIGN KEY (offer_id, order_id, rider_id)
        REFERENCES rider_offers (id, order_id, rider_id)
);

CREATE INDEX idx_rider_assignments_active_rider
    ON rider_assignments (rider_id)
    WHERE released_at IS NULL;

-- Safely enqueue any pre-existing READY unassigned orders from earlier phases.
INSERT INTO dispatch_jobs (order_id, status, next_attempt_at)
SELECT id, 'PENDING', clock_timestamp()
FROM orders
WHERE status = 'READY' AND assigned_rider_id IS NULL
ON CONFLICT (order_id) DO NOTHING;
