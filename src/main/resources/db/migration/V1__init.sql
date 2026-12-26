CREATE TABLE actors (
                        id UUID PRIMARY KEY,
                        name VARCHAR(120) NOT NULL,
                        role VARCHAR(20) NOT NULL CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN')),
                        capacity INT NOT NULL DEFAULT 0 CHECK (capacity >= 0),
                        active_orders INT NOT NULL DEFAULT 0 CHECK (active_orders >= 0 AND active_orders <= capacity),
                        lat DOUBLE PRECISION,
                        lng DOUBLE PRECISION,
                        created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE orders (
                        id UUID PRIMARY KEY,
                        customer_id UUID NOT NULL REFERENCES actors(id),
                        restaurant_id UUID NOT NULL REFERENCES actors(id),
                        assigned_rider_id UUID REFERENCES actors(id),
                        status VARCHAR(20) NOT NULL CHECK (
                            status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')
                            ),
                        payment_status VARCHAR(20) NOT NULL DEFAULT 'PENDING' CHECK (
                            payment_status IN ('PENDING', 'PAID', 'FAILED')
                            ),
                        total NUMERIC(12, 2) NOT NULL CHECK (total >= 0),
                        pickup_lat DOUBLE PRECISION NOT NULL,
                        pickup_lng DOUBLE PRECISION NOT NULL,
                        drop_lat DOUBLE PRECISION NOT NULL,
                        drop_lng DOUBLE PRECISION NOT NULL,
                        placed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                        accepted_at TIMESTAMPTZ,
                        ready_at TIMESTAMPTZ,
                        picked_up_at TIMESTAMPTZ,
                        delivered_at TIMESTAMPTZ,
                        cancelled_at TIMESTAMPTZ,
                        updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_orders_status ON orders(status);
CREATE INDEX idx_orders_assigned_rider ON orders(assigned_rider_id);

CREATE TABLE idempotency_keys (
                                  id BIGSERIAL PRIMARY KEY,
                                  idem_key VARCHAR(255) NOT NULL,
                                  actor_id UUID NOT NULL REFERENCES actors(id),
                                  request_hash VARCHAR(64) NOT NULL,
                                  status_code INT NOT NULL,
                                  response_body TEXT NOT NULL,
                                  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                                  UNIQUE (idem_key, actor_id)
);

CREATE TABLE offers (
                        id UUID PRIMARY KEY,
                        order_id UUID NOT NULL REFERENCES orders(id),
                        rider_id UUID NOT NULL REFERENCES actors(id),
                        status VARCHAR(20) NOT NULL CHECK (
                            status IN ('PENDING', 'ACCEPTED', 'EXPIRED', 'CANCELLED')
                            ),
                        expires_at TIMESTAMPTZ NOT NULL,
                        created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                        responded_at TIMESTAMPTZ,
                        UNIQUE (order_id, rider_id)
);

-- Extra DB-level guarantee: ek order par kabhi 2 ACCEPTED offers nahi ho sakti
CREATE UNIQUE INDEX uq_offers_single_accepted
    ON offers(order_id)
    WHERE status = 'ACCEPTED';

CREATE INDEX idx_offers_pending_expiry
    ON offers(status, expires_at);

CREATE TABLE webhook_events (
                                event_id VARCHAR(255) PRIMARY KEY,
                                event_type VARCHAR(100) NOT NULL,
                                received_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);