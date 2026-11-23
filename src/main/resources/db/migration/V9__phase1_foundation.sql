-- ═══════════════════════════════════════════════════════════════
-- Phase 1 — Foundation: split status model, transmissions, events,
-- findings, outbox, duplicate guard, idempotency
-- ═══════════════════════════════════════════════════════════════

-- ── 1. Invoice: split outcome columns + resubmission chain ──────
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS delivery_status        VARCHAR(30) NOT NULL DEFAULT 'PENDING';
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS tax_status             VARCHAR(30) NOT NULL DEFAULT 'PENDING';
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS idempotency_key        VARCHAR(100);
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS routing_scenario       VARCHAR(40);
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS receiver_participant_id VARCHAR(100);
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS previous_invoice_uuid  VARCHAR(36);
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS dup_guard              BOOLEAN     NOT NULL DEFAULT TRUE;
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS transmitted_at         TIMESTAMP;
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS completed_at           TIMESTAMP;

UPDATE invoices SET environment = 'PRODUCTION' WHERE environment IS NULL;

-- Invoices that never reached the network may be resubmitted with the same number
UPDATE invoices SET dup_guard = FALSE
WHERE status IN ('VALIDATION_FAILED','SCHEMATRON_FAILED','SCHEMATRON_ERROR','XML_BUILD_FAILED',
                 'SIGNING_FAILED','QR_GENERATION_FAILED','PROCESSING_FAILED','FAILED_PERMANENT',
                 'OTA_FAILED','CANCELLED','SUPERSEDED','REJECTED');

-- Existing duplicates (sandbox tests): keep the newest, release the rest
UPDATE invoices i SET dup_guard = FALSE
FROM (SELECT id, ROW_NUMBER() OVER (
             PARTITION BY company_vatin, invoice_number, invoice_type_code, environment
             ORDER BY created_at DESC, id DESC) AS rn
      FROM invoices WHERE dup_guard) d
WHERE i.id = d.id AND d.rn > 1;

CREATE UNIQUE INDEX IF NOT EXISTS ux_invoices_dup_guard
    ON invoices (company_vatin, invoice_number, invoice_type_code, environment)
    WHERE dup_guard;

CREATE UNIQUE INDEX IF NOT EXISTS ux_invoices_idempotency
    ON invoices (client_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_invoices_delivery_status ON invoices (delivery_status);
CREATE INDEX IF NOT EXISTS idx_invoices_tax_status      ON invoices (tax_status);

-- ── 2. Transmissions (every AS4 send/receive: invoice, TDD, MLS) ─
CREATE TABLE IF NOT EXISTS transmissions (
    id                 BIGSERIAL PRIMARY KEY,
    transmission_id    VARCHAR(36)  NOT NULL UNIQUE,   -- SBDH InstanceIdentifier (UUIDv4)
    invoice_uuid       VARCHAR(36),
    client_id          VARCHAR(36),
    environment        VARCHAR(10)  NOT NULL DEFAULT 'PRODUCTION',
    direction          VARCHAR(10)  NOT NULL,          -- OUTBOUND / INBOUND
    doc_kind           VARCHAR(20)  NOT NULL,          -- INVOICE / CREDIT_NOTE / TDD / MLS
    tdd_type           VARCHAR(1),                     -- S / R / D (TDD only)
    sender_id          VARCHAR(120),
    receiver_id        VARCHAR(120),
    counterpart_ap     VARCHAR(60),                    -- remote AP seat id / CN
    document_type_id   VARCHAR(300),
    process_id         VARCHAR(120),
    endpoint_url       VARCHAR(500),
    as4_message_id     VARCHAR(200),
    attempt            INTEGER      NOT NULL DEFAULT 1,
    status             VARCHAR(20)  NOT NULL DEFAULT 'PENDING', -- PENDING/SENT/FAILED/RECEIVED
    mls_code           VARCHAR(2),                     -- AP / AB / RE
    mls_id             VARCHAR(100),
    mls_received_at    TIMESTAMP,
    mls_due_at         TIMESTAMP,
    error_detail       TEXT,
    payload_sha256     VARCHAR(64),
    payload_key        VARCHAR(500),
    created_at         TIMESTAMP    NOT NULL DEFAULT NOW(),
    sent_at            TIMESTAMP,
    updated_at         TIMESTAMP    NOT NULL DEFAULT NOW(),
    CONSTRAINT transmissions_direction_chk CHECK (direction IN ('OUTBOUND','INBOUND')),
    CONSTRAINT transmissions_kind_chk      CHECK (doc_kind IN ('INVOICE','CREDIT_NOTE','TDD','MLS'))
);
CREATE INDEX IF NOT EXISTS idx_tx_invoice_uuid ON transmissions (invoice_uuid);
CREATE INDEX IF NOT EXISTS idx_tx_awaiting_mls ON transmissions (mls_due_at)
    WHERE mls_code IS NULL AND status = 'SENT';

-- ── 3. Invoice events (timeline / audit) ────────────────────────
CREATE TABLE IF NOT EXISTS invoice_events (
    id            BIGSERIAL PRIMARY KEY,
    invoice_uuid  VARCHAR(36)  NOT NULL,
    event_type    VARCHAR(40)  NOT NULL,
    from_status   VARCHAR(30),
    to_status     VARCHAR(30),
    actor         VARCHAR(100),
    detail        TEXT,
    created_at    TIMESTAMP    NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_events_invoice ON invoice_events (invoice_uuid, created_at);

-- ── 4. Findings (validation errors, MLS reasons) as rows ────────
CREATE TABLE IF NOT EXISTS invoice_findings (
    id                  BIGSERIAL PRIMARY KEY,
    invoice_uuid        VARCHAR(36)  NOT NULL,
    transmission_id     VARCHAR(36),
    source              VARCHAR(20)  NOT NULL,   -- BUSINESS/PINT/TDD/MLS_C3/MLS_C5/AS4/SYSTEM
    severity            VARCHAR(10)  NOT NULL,   -- ERROR/WARNING/INFO
    rule_id             VARCHAR(60),
    status_reason_code  VARCHAR(10),             -- SV / BV / ...
    message             TEXT         NOT NULL,
    location            VARCHAR(1000),
    active              BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at          TIMESTAMP    NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_findings_invoice ON invoice_findings (invoice_uuid) WHERE active;

-- ── 5. Transactional outbox ─────────────────────────────────────
CREATE TABLE IF NOT EXISTS outbox_events (
    id            BIGSERIAL PRIMARY KEY,
    aggregate_id  VARCHAR(36)  NOT NULL,
    topic         VARCHAR(100) NOT NULL,
    msg_key       VARCHAR(100),
    payload       TEXT         NOT NULL,
    status        VARCHAR(10)  NOT NULL DEFAULT 'NEW',   -- NEW / SENT / FAILED
    attempts      INTEGER      NOT NULL DEFAULT 0,
    last_error    TEXT,
    created_at    TIMESTAMP    NOT NULL DEFAULT NOW(),
    sent_at       TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_outbox_new ON outbox_events (id) WHERE status = 'NEW';