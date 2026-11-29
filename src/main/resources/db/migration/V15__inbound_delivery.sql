-- ═══════════════════════════════════════════════════════════════
-- Phase 4.2 — delivery of received documents to C4 + buyer decisions
-- ═══════════════════════════════════════════════════════════════
ALTER TABLE clients ADD COLUMN IF NOT EXISTS inbound_delivery_mode  VARCHAR(10) NOT NULL DEFAULT 'API'; -- API / WEBHOOK / ODOO
ALTER TABLE clients ADD COLUMN IF NOT EXISTS inbound_webhook_url    VARCHAR(500);
ALTER TABLE clients ADD COLUMN IF NOT EXISTS inbound_webhook_secret VARCHAR(100);

ALTER TABLE received_documents ADD COLUMN IF NOT EXISTS delivery_attempts     INT NOT NULL DEFAULT 0;
ALTER TABLE received_documents ADD COLUMN IF NOT EXISTS next_delivery_at      TIMESTAMP;
ALTER TABLE received_documents ADD COLUMN IF NOT EXISTS delivery_deadline     TIMESTAMP;
ALTER TABLE received_documents ADD COLUMN IF NOT EXISTS delivery_confirmed_at TIMESTAMP;
ALTER TABLE received_documents ADD COLUMN IF NOT EXISTS delivery_ref          VARCHAR(200);  -- client-side id (e.g. Odoo bill id)
ALTER TABLE received_documents ADD COLUMN IF NOT EXISTS last_push_error       TEXT;
ALTER TABLE received_documents ADD COLUMN IF NOT EXISTS business_reason_code  VARCHAR(30);

CREATE INDEX IF NOT EXISTS idx_received_delivering
    ON received_documents (next_delivery_at) WHERE status = 'DELIVERING';
CREATE INDEX IF NOT EXISTS idx_received_changes
    ON received_documents (client_id, updated_at, id);