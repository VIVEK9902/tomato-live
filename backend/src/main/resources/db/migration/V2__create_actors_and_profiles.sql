-- Phase 03: persistent actor identities and role-scoped profile tables.
-- Uses composite (id, role) foreign keys to guarantee each profile matches its actor role.
-- Rider live coordinates are intentionally NOT stored here; they move to Redis GEO in Phase 06.

CREATE TABLE actors (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    role         VARCHAR(16) NOT NULL,
    display_name VARCHAR(120) NOT NULL,
    is_active    BOOLEAN NOT NULL DEFAULT TRUE,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_actors_role CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN')),
    CONSTRAINT chk_actors_display_name_nonempty CHECK (length(btrim(display_name)) > 0),
    CONSTRAINT uq_actors_id_role UNIQUE (id, role)
);

CREATE INDEX idx_actors_role_active ON actors (role, is_active);

CREATE TABLE customer_profiles (
    actor_id          UUID PRIMARY KEY,
    role              VARCHAR(16) NOT NULL DEFAULT 'CUSTOMER',
    default_latitude  NUMERIC(9, 6) NOT NULL,
    default_longitude NUMERIC(9, 6) NOT NULL,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_customer_profile_role CHECK (role = 'CUSTOMER'),
    CONSTRAINT chk_customer_latitude CHECK (default_latitude BETWEEN -90 AND 90),
    CONSTRAINT chk_customer_longitude CHECK (default_longitude BETWEEN -180 AND 180),
    CONSTRAINT fk_customer_profiles_actor FOREIGN KEY (actor_id, role)
        REFERENCES actors (id, role) ON DELETE CASCADE
);

CREATE TABLE restaurant_profiles (
    actor_id        UUID PRIMARY KEY,
    role            VARCHAR(16) NOT NULL DEFAULT 'RESTAURANT',
    restaurant_name VARCHAR(160) NOT NULL,
    latitude        NUMERIC(9, 6) NOT NULL,
    longitude       NUMERIC(9, 6) NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_restaurant_profile_role CHECK (role = 'RESTAURANT'),
    CONSTRAINT chk_restaurant_name_nonempty CHECK (length(btrim(restaurant_name)) > 0),
    CONSTRAINT chk_restaurant_latitude CHECK (latitude BETWEEN -90 AND 90),
    CONSTRAINT chk_restaurant_longitude CHECK (longitude BETWEEN -180 AND 180),
    CONSTRAINT fk_restaurant_profiles_actor FOREIGN KEY (actor_id, role)
        REFERENCES actors (id, role) ON DELETE CASCADE
);

-- rider_profiles.actor_id serves as the lockable row (SELECT ... FOR UPDATE)
-- for capacity-changing dispatch and offer acceptance transactions in Phases 07-08.
CREATE TABLE rider_profiles (
    actor_id   UUID PRIMARY KEY,
    role       VARCHAR(16) NOT NULL DEFAULT 'RIDER',
    capacity   INTEGER NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_rider_profile_role CHECK (role = 'RIDER'),
    CONSTRAINT chk_rider_capacity_positive CHECK (capacity > 0),
    CONSTRAINT fk_rider_profiles_actor FOREIGN KEY (actor_id, role)
        REFERENCES actors (id, role) ON DELETE CASCADE
);
