-- ═══════════════════════════════════════════════════════════════
-- Phase 5.1 — operator actions on outbound invoices
-- ═══════════════════════════════════════════════════════════════
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS held_from_status VARCHAR(30);
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS hold_reason      TEXT;
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS held_at          TIMESTAMP;
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS held_by          VARCHAR(150);
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS cancelled_at     TIMESTAMP;
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS cancel_reason    TEXT;
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS superseded_by    VARCHAR(36);
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS operator_retries INT NOT NULL DEFAULT 0;

CREATE INDEX IF NOT EXISTS idx_invoices_status_updated ON invoices (status, updated_at);