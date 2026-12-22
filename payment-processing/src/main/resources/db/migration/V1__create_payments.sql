CREATE TABLE payments (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    merchant_reference VARCHAR(80) NOT NULL UNIQUE,
    amount DECIMAL(10,2) NOT NULL CHECK (amount > 0),
    currency VARCHAR(3) NOT NULL CHECK (currency IN ('USD', 'EUR', 'GBP', 'CAD', 'AUD')),
    status VARCHAR(32) NOT NULL CHECK (status IN (
        'CREATED', 'ORDER_CREATING', 'ORDER_CREATE_UNKNOWN', 'AWAITING_APPROVAL',
        'APPROVED', 'CAPTURE_IN_PROGRESS', 'CAPTURE_UNKNOWN', 'CAPTURE_PENDING',
        'SUCCEEDED', 'FAILED', 'CANCELLED'
    )),
    create_request_id VARCHAR(36) NOT NULL UNIQUE,
    capture_request_id VARCHAR(36) NOT NULL UNIQUE,
    paypal_order_id VARCHAR(64) UNIQUE,
    approval_url VARCHAR(2048),
    capture_id VARCHAR(64) UNIQUE,
    last_error_code VARCHAR(64),
    create_first_attempt_ms BIGINT,
    capture_first_attempt_ms BIGINT,
    created_at_ms BIGINT NOT NULL,
    updated_at_ms BIGINT NOT NULL,
    version BIGINT NOT NULL CHECK (version >= 0),
    CONSTRAINT distinct_operation_keys CHECK (create_request_id <> capture_request_id)
);
