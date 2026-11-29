-- ═══════════════════════════════════════════════════════════════
-- Phase 4.4 — imports (SA §6.5): self-billed PINT + TDD for foreign suppliers
-- ═══════════════════════════════════════════════════════════════
ALTER TABLE clients ADD COLUMN IF NOT EXISTS address_street            VARCHAR(255);
ALTER TABLE clients ADD COLUMN IF NOT EXISTS address_additional_street VARCHAR(255);
ALTER TABLE clients ADD COLUMN IF NOT EXISTS address_city              VARCHAR(100);
ALTER TABLE clients ADD COLUMN IF NOT EXISTS address_postal_zone       VARCHAR(20);
ALTER TABLE clients ADD COLUMN IF NOT EXISTS address_line              VARCHAR(255);
ALTER TABLE clients ADD COLUMN IF NOT EXISTS importer_customs_id       VARCHAR(50);

ALTER TABLE received_documents ADD COLUMN IF NOT EXISTS source                  VARCHAR(10) NOT NULL DEFAULT 'PEPPOL'; -- PEPPOL / MANUAL
ALTER TABLE received_documents ADD COLUMN IF NOT EXISTS is_import               BOOLEAN     NOT NULL DEFAULT FALSE;
ALTER TABLE received_documents ADD COLUMN IF NOT EXISTS import_type             VARCHAR(10);   -- GOODS / SERVICES
ALTER TABLE received_documents ADD COLUMN IF NOT EXISTS import_status           VARCHAR(20);   -- ACTION_REQUIRED / SUBMITTED / REPORTED / SB_ONLY
ALTER TABLE received_documents ADD COLUMN IF NOT EXISTS import_details          TEXT;          -- last ImportRequest (JSON)
ALTER TABLE received_documents ADD COLUMN IF NOT EXISTS sb_number               VARCHAR(50);
ALTER TABLE received_documents ADD COLUMN IF NOT EXISTS sb_uuid_v5              VARCHAR(36);
ALTER TABLE received_documents ADD COLUMN IF NOT EXISTS sb_payload_key          VARCHAR(500);
ALTER TABLE received_documents ADD COLUMN IF NOT EXISTS sb_tax_amount           DECIMAL(18,3);
ALTER TABLE received_documents ADD COLUMN IF NOT EXISTS sb_total_incl_tax       DECIMAL(18,3);
ALTER TABLE received_documents ADD COLUMN IF NOT EXISTS tdd_revision            VARCHAR(1);    -- S / R
ALTER TABLE received_documents ADD COLUMN IF NOT EXISTS original_attachment_key VARCHAR(500);

CREATE UNIQUE INDEX IF NOT EXISTS ux_received_sb_number
    ON received_documents (client_id, sb_number) WHERE sb_number IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_received_import
    ON received_documents (client_id, import_status) WHERE is_import;

CREATE SEQUENCE IF NOT EXISTS import_sb_seq START 1;