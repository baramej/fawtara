-- Channel the invoice came in through: API (direct ERP call), PORTAL (Odoo form), EXCEL (Odoo bulk upload)
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS source VARCHAR(20) NOT NULL DEFAULT 'API';
CREATE INDEX IF NOT EXISTS idx_invoices_client_id ON invoices (client_id);