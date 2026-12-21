CREATE TABLE shop_settings (
    setting_key   VARCHAR(64) PRIMARY KEY,
    setting_value VARCHAR(255) NOT NULL
);

CREATE TABLE categories (
    id         VARCHAR(64) PRIMARY KEY,
    name       VARCHAR(120) NOT NULL,
    sort_order INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE products (
    id           VARCHAR(64) PRIMARY KEY,
    category_id  VARCHAR(64)  NOT NULL,
    name         VARCHAR(120) NOT NULL,
    price_minor  BIGINT       NOT NULL,
    currency     VARCHAR(3)   NOT NULL,
    stock        INTEGER      NOT NULL,
    active       BOOLEAN      NOT NULL DEFAULT TRUE,
    sort_order   INTEGER      NOT NULL DEFAULT 0,
    CONSTRAINT fk_products_category FOREIGN KEY (category_id) REFERENCES categories (id),
    CONSTRAINT chk_products_price CHECK (price_minor >= 0),
    CONSTRAINT chk_products_stock CHECK (stock >= 0)
);

CREATE TABLE combo_offers (
    id                 VARCHAR(64)  PRIMARY KEY,
    name               VARCHAR(120) NOT NULL,
    first_item_id      VARCHAR(64)  NOT NULL,
    second_item_id     VARCHAR(64)  NOT NULL,
    bundle_price_minor BIGINT       NOT NULL,
    active             BOOLEAN      NOT NULL,
    CONSTRAINT fk_combo_first FOREIGN KEY (first_item_id) REFERENCES products (id),
    CONSTRAINT fk_combo_second FOREIGN KEY (second_item_id) REFERENCES products (id),
    CONSTRAINT chk_combo_distinct CHECK (first_item_id <> second_item_id),
    CONSTRAINT chk_combo_bundle_price CHECK (bundle_price_minor >= 0)
);

CREATE TABLE orders (
    id             UUID PRIMARY KEY,
    order_number   VARCHAR(32)  NOT NULL UNIQUE,
    order_seq      BIGINT       NOT NULL UNIQUE,
    customer_name  VARCHAR(80)  NOT NULL,
    status         VARCHAR(24)  NOT NULL,
    currency       VARCHAR(3)   NOT NULL,
    subtotal_minor BIGINT       NOT NULL,
    discount_minor BIGINT       NOT NULL,
    total_minor    BIGINT       NOT NULL,
    created_at     TIMESTAMP WITH TIME ZONE NOT NULL,
    paid_at        TIMESTAMP WITH TIME ZONE NULL,
    CONSTRAINT chk_orders_status CHECK (status IN ('PENDING_PAYMENT', 'PAID'))
);

CREATE INDEX idx_orders_paid_at ON orders (status, paid_at, order_number);

CREATE TABLE order_lines (
    order_id         UUID         NOT NULL,
    line_index       INTEGER      NOT NULL,
    item_id          VARCHAR(64)  NOT NULL,
    name             VARCHAR(120) NOT NULL,
    unit_price_minor BIGINT       NOT NULL,
    quantity         INTEGER      NOT NULL,
    line_total_minor BIGINT       NOT NULL,
    CONSTRAINT pk_order_lines PRIMARY KEY (order_id, line_index),
    CONSTRAINT fk_order_lines_order FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE
);

CREATE TABLE order_discounts (
    order_id                  UUID         NOT NULL,
    offer_id                  VARCHAR(64)  NOT NULL,
    offer_name                VARCHAR(120) NOT NULL,
    bundles                   INTEGER      NOT NULL,
    discount_per_bundle_minor BIGINT       NOT NULL,
    discount_minor            BIGINT       NOT NULL,
    CONSTRAINT pk_order_discounts PRIMARY KEY (order_id, offer_id),
    CONSTRAINT fk_order_discounts_order FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE
);

CREATE TABLE order_sequence (
    id         INTEGER PRIMARY KEY,
    next_value BIGINT NOT NULL
);

CREATE TABLE idempotency_keys (
    scope           VARCHAR(128) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash    VARCHAR(64)  NOT NULL,
    response_status INTEGER      NOT NULL,
    response_body   CLOB         NOT NULL,
    created_at      TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_idempotency_keys PRIMARY KEY (scope, idempotency_key)
);

CREATE TABLE payment_attempts (
    id          UUID         NOT NULL PRIMARY KEY,
    order_id    UUID         NOT NULL,
    request_key VARCHAR(128) NOT NULL,
    outcome     VARCHAR(24)  NOT NULL,
    created_at  TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT fk_payment_order FOREIGN KEY (order_id) REFERENCES orders (id),
    CONSTRAINT uq_payment_request_key UNIQUE (order_id, request_key),
    CONSTRAINT chk_payment_outcome CHECK (outcome IN ('APPROVED', 'DECLINED'))
);

CREATE TABLE receipts (
    order_id       UUID         PRIMARY KEY,
    order_number   VARCHAR(32)  NOT NULL,
    customer_name  VARCHAR(80)  NOT NULL,
    currency       VARCHAR(3)   NOT NULL,
    subtotal_minor BIGINT       NOT NULL,
    discount_minor BIGINT       NOT NULL,
    total_minor    BIGINT       NOT NULL,
    paid_at        TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT fk_receipt_order FOREIGN KEY (order_id) REFERENCES orders (id)
);
