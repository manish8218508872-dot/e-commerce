-- Initial schema for MySQL 8.4. Run against an empty database.
-- Use UTC for all application connections and store prices in minor currency units.

CREATE TABLE product (
    id BIGINT NOT NULL AUTO_INCREMENT,
    name VARCHAR(200) NOT NULL,
    description TEXT,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    PRIMARY KEY (id),
    KEY ix_product_browse (is_active, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE sku (
    id BIGINT NOT NULL AUTO_INCREMENT,
    product_id BIGINT NOT NULL,
    code VARCHAR(64) NOT NULL,
    variant_name VARCHAR(200) NOT NULL,
    price_minor BIGINT NOT NULL,
    currency CHAR(3) CHARACTER SET ascii NOT NULL,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    PRIMARY KEY (id),
    UNIQUE KEY uq_sku_code (code),
    KEY ix_sku_product_active (product_id, is_active),
    CONSTRAINT fk_sku_product FOREIGN KEY (product_id) REFERENCES product (id),
    CONSTRAINT ck_sku_price CHECK (price_minor >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE inventory (
    sku_id BIGINT NOT NULL,
    available_quantity INT NOT NULL DEFAULT 0,
    held_quantity INT NOT NULL DEFAULT 0,
    PRIMARY KEY (sku_id),
    CONSTRAINT fk_inventory_sku FOREIGN KEY (sku_id) REFERENCES sku (id),
    CONSTRAINT ck_inventory_available CHECK (available_quantity >= 0),
    CONSTRAINT ck_inventory_held CHECK (held_quantity >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE cart (
    id BIGINT NOT NULL AUTO_INCREMENT,
    customer_id BIGINT NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    last_checked_out_version BIGINT,
    PRIMARY KEY (id),
    UNIQUE KEY uq_cart_customer (customer_id),
    CONSTRAINT ck_cart_version CHECK (version >= 0),
    CONSTRAINT ck_cart_checked_out_version CHECK (
        last_checked_out_version IS NULL OR last_checked_out_version BETWEEN 0 AND version
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE cart_item (
    cart_id BIGINT NOT NULL,
    sku_id BIGINT NOT NULL,
    quantity INT NOT NULL,
    PRIMARY KEY (cart_id, sku_id),
    CONSTRAINT fk_cart_item_cart FOREIGN KEY (cart_id) REFERENCES cart (id),
    CONSTRAINT fk_cart_item_sku FOREIGN KEY (sku_id) REFERENCES sku (id),
    CONSTRAINT ck_cart_item_quantity CHECK (quantity > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE orders (
    id BIGINT NOT NULL AUTO_INCREMENT,
    customer_id BIGINT NOT NULL,
    cart_version BIGINT NOT NULL,
    status ENUM('PENDING_PAYMENT', 'PENDING_CAPTURE', 'CONFIRMED', 'PAYMENT_FAILED', 'EXPIRED')
        NOT NULL DEFAULT 'PENDING_PAYMENT',
    total_minor BIGINT NOT NULL,
    currency CHAR(3) CHARACTER SET ascii NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_order_cart_version (customer_id, cart_version),
    KEY ix_order_customer_history (customer_id, created_at, id),
    CONSTRAINT fk_order_cart_customer FOREIGN KEY (customer_id) REFERENCES cart (customer_id),
    CONSTRAINT ck_order_cart_version CHECK (cart_version >= 0),
    CONSTRAINT ck_order_total CHECK (total_minor >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE order_item (
    order_id BIGINT NOT NULL,
    sku_id BIGINT NOT NULL,
    sku_code VARCHAR(64) NOT NULL,
    product_name VARCHAR(200) NOT NULL,
    variant_name VARCHAR(200) NOT NULL,
    unit_price_minor BIGINT NOT NULL,
    quantity INT NOT NULL,
    PRIMARY KEY (order_id, sku_id),
    CONSTRAINT fk_order_item_order FOREIGN KEY (order_id) REFERENCES orders (id),
    CONSTRAINT fk_order_item_sku FOREIGN KEY (sku_id) REFERENCES sku (id),
    CONSTRAINT ck_order_item_price CHECK (unit_price_minor >= 0),
    CONSTRAINT ck_order_item_quantity CHECK (quantity > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE reservation (
    id BIGINT NOT NULL AUTO_INCREMENT,
    order_id BIGINT NOT NULL,
    status ENUM('HELD', 'CONSUMED', 'RELEASED', 'EXPIRED', 'RESTOCKED')
        NOT NULL DEFAULT 'HELD',
    expires_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_reservation_order (order_id),
    KEY ix_reservation_expiry (status, expires_at, id),
    CONSTRAINT fk_reservation_order FOREIGN KEY (order_id) REFERENCES orders (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE reservation_item (
    reservation_id BIGINT NOT NULL,
    sku_id BIGINT NOT NULL,
    quantity INT NOT NULL,
    PRIMARY KEY (reservation_id, sku_id),
    CONSTRAINT fk_reservation_item_reservation FOREIGN KEY (reservation_id) REFERENCES reservation (id),
    CONSTRAINT fk_reservation_item_inventory FOREIGN KEY (sku_id) REFERENCES inventory (sku_id),
    CONSTRAINT ck_reservation_item_quantity CHECK (quantity > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE checkout_request (
    customer_id BIGINT NOT NULL,
    idempotency_key VARBINARY(128) NOT NULL,
    request_fingerprint BINARY(32) NOT NULL,
    order_id BIGINT NOT NULL,
    PRIMARY KEY (customer_id, idempotency_key),
    UNIQUE KEY uq_checkout_request_order (order_id),
    CONSTRAINT fk_checkout_request_order FOREIGN KEY (order_id) REFERENCES orders (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE payment_attempt (
    id BIGINT NOT NULL AUTO_INCREMENT,
    order_id BIGINT NOT NULL,
    provider VARBINARY(32) NOT NULL,
    payment_method_reference VARBINARY(255) NOT NULL,
    provider_payment_id VARBINARY(255),
    status ENUM(
        'PENDING', 'REQUIRES_ACTION', 'AUTHORIZED', 'DECLINED',
        'CAPTURED', 'CAPTURE_FAILED', 'VOIDED'
    ) NOT NULL DEFAULT 'PENDING',
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_payment_attempt_order (order_id),
    UNIQUE KEY uq_payment_provider_id (provider, provider_payment_id),
    KEY ix_payment_status_updated (status, updated_at, id),
    CONSTRAINT fk_payment_attempt_order FOREIGN KEY (order_id) REFERENCES orders (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE payment_event (
    id BIGINT NOT NULL AUTO_INCREMENT,
    provider VARBINARY(32) NOT NULL,
    provider_event_id VARBINARY(255) NOT NULL,
    provider_payment_id VARBINARY(255) NOT NULL,
    event_type VARCHAR(100) NOT NULL,
    received_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    processed_at DATETIME(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_payment_event_provider_id (provider, provider_event_id),
    KEY ix_payment_event_pending (processed_at, received_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE outbox (
    id BIGINT NOT NULL AUTO_INCREMENT,
    payment_attempt_id BIGINT NOT NULL,
    operation ENUM('AUTHORIZE', 'CAPTURE', 'VOID') NOT NULL,
    operation_key VARBINARY(128) NOT NULL,
    status ENUM('PENDING', 'PROCESSING', 'COMPLETED') NOT NULL DEFAULT 'PENDING',
    attempt_count INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    lease_token BINARY(16),
    lease_expires_at DATETIME(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_outbox_attempt_operation (payment_attempt_id, operation),
    UNIQUE KEY uq_outbox_operation_key (operation_key),
    KEY ix_outbox_pending (status, next_attempt_at, id),
    KEY ix_outbox_expired_leases (status, lease_expires_at, id),
    CONSTRAINT fk_outbox_payment_attempt FOREIGN KEY (payment_attempt_id) REFERENCES payment_attempt (id),
    CONSTRAINT ck_outbox_attempt_count CHECK (attempt_count >= 0),
    CONSTRAINT ck_outbox_lease CHECK (
        (status = 'PROCESSING' AND lease_token IS NOT NULL AND lease_expires_at IS NOT NULL)
        OR (status IN ('PENDING', 'COMPLETED') AND lease_token IS NULL AND lease_expires_at IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
