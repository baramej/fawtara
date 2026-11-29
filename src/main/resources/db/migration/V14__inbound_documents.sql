-- ═══════════════════════════════════════════════════════════════
-- Phase 4 — documents received as C3 on behalf of our clients (C4)
-- ═══════════════════════════════════════════════════════════════
CREATE TABLE IF NOT EXISTS received_documents (
    id                  BIGSERIAL PRIMARY KEY,
    received_uuid       VARCHAR(36)  NOT NULL UNIQUE,
    client_id           VARCHAR(36),                      -- NULL = receiver not one of our clients
    environment         VARCHAR(10)  NOT NULL DEFAULT 'PRODUCTION',
    -- transport
    sbdh_instance_id    VARCHAR(100) NOT NULL UNIQUE,     -- duplicate guard
    as4_message_id      VARCHAR(200),
    sender_participant  VARCHAR(150),
    receiver_participant VARCHAR(150),
    receiver_scheme     VARCHAR(60),
    receiver_value      VARCHAR(100),
    document_type_id    VARCHAR(300),
    doc_kind            VARCHAR(20)  NOT NULL,            -- INVOICE / CREDIT_NOTE
    self_billing        BOOLEAN      NOT NULL DEFAULT FALSE,
    sender_ap           VARCHAR(60),
    sender_ap_cert      TEXT,                             -- Base64 DER, needed to send the MLS
    mls_to_scheme       VARCHAR(60),
    mls_to_participant  VARCHAR(150),
    mls_to_spid         VARCHAR(100),
    payload_key         VARCHAR(500),
    sbd_key             VARCHAR(500),
    payload_sha256      VARCHAR(64),
    -- business metadata (extracted)
    invoice_number      VARCHAR(100),
    invoice_type_code   VARCHAR(10),
    invoice_uuid_v5     VARCHAR(36),
    declared_uuid       VARCHAR(100),
    issue_date          DATE,
    currency_code       VARCHAR(3),
    seller_vatin        VARCHAR(30),
    seller_name         VARCHAR(255),
    buyer_vatin         VARCHAR(30),
    buyer_name          VARCHAR(255),
    total_excl_tax      DECIMAL(18,3),
    total_tax           DECIMAL(18,3),
    total_incl_tax      DECIMAL(18,3),
    -- processing
    status              VARCHAR(20)  NOT NULL DEFAULT 'RECEIVED',  -- RECEIVED/VALIDATED/REJECTED/DELIVERED
    delivery_channel    VARCHAR(20),
    delivered_at        TIMESTAMP,
    mls_code            VARCHAR(4),                       -- AP / AB / RE (MOCK in sandbox)
    mls_sent_at         TIMESTAMP,
    mls_transmission_id VARCHAR(36),
    tax_status          VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    tdd_uuid            VARCHAR(36),
    -- buyer's business decision (Step 4.2/4.3)
    business_status     VARCHAR(20)  NOT NULL DEFAULT 'NEW',       -- NEW/ACCEPTED/DISPUTED/REJECTED
    business_note       TEXT,
    business_updated_at TIMESTAMP,
    error_detail        TEXT,
    received_at         TIMESTAMP    NOT NULL DEFAULT NOW(),
    created_at          TIMESTAMP    NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMP    NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_received_client  ON received_documents (client_id, received_at DESC);
CREATE INDEX IF NOT EXISTS idx_received_updated ON received_documents (client_id, updated_at);
CREATE INDEX IF NOT EXISTS idx_received_status  ON received_documents (status);

-- Transmissions that belong to a received document (our MLS, our role-02 TDD)
ALTER TABLE transmissions ADD COLUMN IF NOT EXISTS received_uuid VARCHAR(36);
CREATE INDEX IF NOT EXISTS idx_tx_received_uuid ON transmissions (received_uuid);