-- Per-client Tax Authority identifier for TDD ReceivingParty (SA §10.3.2),
-- e.g. 001090-TaxAuthority.OM. NULL → fawtara.peppol.tax-authority-id default.
ALTER TABLE clients ADD COLUMN IF NOT EXISTS tax_authority_id VARCHAR(100);