-- ═══════════════════════════════════════════════════════════════
-- Phase 1 / Step 4 — map pre-Phase-1 statuses, drop clearance_id
-- (Oman is a reporting model: there is no clearance ID)
-- ═══════════════════════════════════════════════════════════════

-- 1. Timeline record of the migration (before values change)
INSERT INTO invoice_events (invoice_uuid, event_type, from_status, to_status, actor, detail)
SELECT invoice_uuid, 'LEGACY_MIGRATED', status,
       CASE
           WHEN status = 'CLEARED' THEN 'COMPLETED'
           WHEN status IN ('VALIDATION_FAILED','SCHEMATRON_FAILED') THEN 'VALIDATION_FAILED'
           ELSE 'FAILED'
       END,
       'flyway', 'Pre-Phase-1 status mapped to the delivery/tax model'
FROM invoices
WHERE status IN ('CLEARED','SCHEMATRON_FAILED','SCHEMATRON_ERROR','XML_BUILD_FAILED',
                 'SIGNING_FAILED','QR_GENERATION_FAILED','PROCESSING_FAILED',
                 'FAILED_PERMANENT','OTA_FAILED','REJECTED');

-- 2. Sent before MLS tracking existed → completed, delivery/tax = sent
UPDATE invoices
SET status          = 'COMPLETED',
    delivery_status = 'SENT',
    tax_status      = CASE WHEN minio_tdd_key IS NOT NULL THEN 'TDD_SENT' ELSE 'PENDING' END,
    transmitted_at  = COALESCE(transmitted_at, updated_at),
    completed_at    = COALESCE(completed_at, updated_at)
WHERE status = 'CLEARED';

-- 3. Data problems
UPDATE invoices SET status = 'VALIDATION_FAILED', dup_guard = FALSE
WHERE status = 'SCHEMATRON_FAILED';

-- 4. Transport failure
UPDATE invoices SET status = 'FAILED', delivery_status = 'FAILED', dup_guard = FALSE
WHERE status = 'OTA_FAILED';

-- 5. Technical failures before the network
UPDATE invoices SET status = 'FAILED', dup_guard = FALSE
WHERE status IN ('SCHEMATRON_ERROR','XML_BUILD_FAILED','SIGNING_FAILED',
                 'QR_GENERATION_FAILED','PROCESSING_FAILED','FAILED_PERMANENT','REJECTED');

-- 6. No clearance in Oman
ALTER TABLE invoices DROP COLUMN IF EXISTS clearance_id;