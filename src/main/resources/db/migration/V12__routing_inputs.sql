-- Routing inputs (SA §10.3.1)
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS deemed_supply_not_shared BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS buyer_participant_id     VARCHAR(150);  -- explicit Peppol ID (international buyers)
CREATE INDEX IF NOT EXISTS idx_invoices_routing ON invoices (routing_scenario);