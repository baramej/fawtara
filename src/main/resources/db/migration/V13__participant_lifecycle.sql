-- ═══════════════════════════════════════════════════════════════
-- Phase 3 — participant lifecycle on the OTA central SMP
-- ═══════════════════════════════════════════════════════════════

-- 1. Oman participant scheme is 0248 (SA §10.3.1) — fix existing clients
ALTER TABLE clients ALTER COLUMN participant_scheme SET DEFAULT '0248';
UPDATE clients
SET participant_scheme = '0248',
    participant_id     = '0248:' || vatin
WHERE vatin LIKE 'OM%' AND (participant_scheme <> '0248' OR participant_id <> '0248:' || vatin);

-- Old code registered only the AP, never the client → their flag is not trustworthy
UPDATE clients SET smp_registered = FALSE, smp_registered_at = NULL
WHERE vatin LIKE 'OM%';

-- 2. One row per client × document type registered on the SMP
CREATE TABLE IF NOT EXISTS client_smp_registrations (
    id                BIGSERIAL PRIMARY KEY,
    client_id         VARCHAR(36)  NOT NULL REFERENCES clients(client_id),
    document_type     VARCHAR(20)  NOT NULL,   -- INVOICE / CREDIT_NOTE / SB_INVOICE / SB_CREDIT_NOTE
    document_type_id  VARCHAR(300) NOT NULL,
    process_id        VARCHAR(100) NOT NULL,
    status            VARCHAR(20)  NOT NULL DEFAULT 'PENDING',  -- PENDING/REGISTERED/FAILED/REMOVED
    last_http_status  INTEGER,
    last_error        TEXT,
    registered_at     TIMESTAMP,
    removed_at        TIMESTAMP,
    created_at        TIMESTAMP    NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMP    NOT NULL DEFAULT NOW(),
    CONSTRAINT ux_client_doc UNIQUE (client_id, document_type)
);

-- 3. Fawtara Portal relationship requests + SLA (SA §3.2 / §3.4)
CREATE TABLE IF NOT EXISTS relationship_requests (
    id                BIGSERIAL PRIMARY KEY,
    request_id        VARCHAR(36)  NOT NULL UNIQUE,
    client_id         VARCHAR(36),                 -- null until the taxpayer is onboarded
    vatin             VARCHAR(20)  NOT NULL,
    company_name      VARCHAR(255),
    request_type      VARCHAR(20)  NOT NULL,       -- CONNECT / DISCONNECT / SWITCH_IN / SWITCH_OUT
    status            VARCHAR(20)  NOT NULL DEFAULT 'OPEN',  -- OPEN/ACCEPTED/COMPLETED/OVERDUE/WITHDRAWN
    portal_reference  VARCHAR(100),
    received_at       TIMESTAMP    NOT NULL,
    accepted_at       TIMESTAMP,
    due_at            TIMESTAMP,
    completed_at      TIMESTAMP,
    warned_at         TIMESTAMP,
    notes             TEXT,
    created_by        VARCHAR(100),
    created_at        TIMESTAMP    NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMP    NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_relreq_open ON relationship_requests (due_at)
    WHERE status IN ('OPEN','ACCEPTED');
CREATE INDEX IF NOT EXISTS idx_relreq_vatin ON relationship_requests (vatin);