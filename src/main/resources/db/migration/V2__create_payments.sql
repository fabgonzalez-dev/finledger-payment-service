CREATE TABLE payments (
    id UUID PRIMARY KEY,
    account_id UUID NOT NULL,
    payment_reference VARCHAR(64) NOT NULL UNIQUE,
    idempotency_key VARCHAR(128) NOT NULL,
    amount NUMERIC(19, 2) NOT NULL,
    currency CHAR(3) NOT NULL,
    description VARCHAR(255),
    status VARCHAR(20) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_payments_account FOREIGN KEY (account_id) REFERENCES accounts (id),
    CONSTRAINT ck_payments_amount CHECK (amount > 0),
    CONSTRAINT ck_payments_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_payments_status CHECK (status = 'COMPLETED'),
    CONSTRAINT ck_payments_key CHECK (idempotency_key ~ '[^[:space:]]')
);

CREATE INDEX idx_payments_account_key ON payments (account_id, idempotency_key);
CREATE INDEX idx_payments_account_history ON payments (account_id, created_at DESC, id DESC);
