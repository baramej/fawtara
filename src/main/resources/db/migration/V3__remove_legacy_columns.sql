-- ═══════════════════════════════════════════════════════════════════
-- V3 — Remove legacy columns from V1 that are no longer needed
--
-- tax_category moved to invoice_lines.vat_category_code (IBT-151)
-- total_amount_with_tax moved to proper decimal column in V2
-- ═══════════════════════════════════════════════════════════════════

-- Remove old tax_category column (was NOT NULL — causing the error)
-- Tax category now lives on each invoice line (IBG-30 / IBT-151)
ALTER TABLE invoices DROP COLUMN IF EXISTS tax_category;

-- Remove old total columns from V1 that were replaced in V2
-- with proper DECIMAL(18,3) versions
ALTER TABLE invoices DROP COLUMN IF EXISTS total_amount_with_tax_old;