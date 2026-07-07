-- ═══════════════════════════════════════════════════════════════════
-- V2 — Add missing PINT-OM fields to invoices table
--      Create invoice_lines table
--
-- Based on:
--   PINT OM Billing Process v1.0.0 — Semantic model (2026-04-22)
--   Oman Solution Reference Architecture v1.0.1 (2026-05-22)
-- ═══════════════════════════════════════════════════════════════════

-- ───────────────────────────────────────────────────────────────────
-- SECTION 1 — Add missing columns to invoices table
-- ───────────────────────────────────────────────────────────────────

ALTER TABLE invoices

    -- ── Invoice Header Fields ──────────────────────────────────────

    -- IBT-168 — Invoice issue time (HH:MM:SS)
    -- Mandatory for B2C (required for QR code)
    ADD COLUMN IF NOT EXISTS issue_time          VARCHAR(8),

    -- IBT-002 — Issue date (already exists as VARCHAR — rename handled below)
    -- Adding as proper DATE type column
    ADD COLUMN IF NOT EXISTS issue_date          DATE,

    -- IBT-003 — Invoice type code (380/381/384/389)
    ADD COLUMN IF NOT EXISTS invoice_type_code   VARCHAR(10),

    -- BTOM-001 — Transaction type (B2B/B2C/B2G/G2B/G2G)
    ADD COLUMN IF NOT EXISTS transaction_type    VARCHAR(10),

    -- IBT-005 — Currency code (OMR)
    ADD COLUMN IF NOT EXISTS currency_code       VARCHAR(3) DEFAULT 'OMR',

    -- IBT-006 — Tax accounting currency (optional)
    ADD COLUMN IF NOT EXISTS tax_accounting_currency VARCHAR(3),

    -- IBT-009 — Payment due date
    ADD COLUMN IF NOT EXISTS payment_due_date    DATE,

    -- IBT-010 — Buyer reference
    ADD COLUMN IF NOT EXISTS buyer_reference     VARCHAR(255),

    -- IBT-011 — Project reference
    ADD COLUMN IF NOT EXISTS project_reference   VARCHAR(255),

    -- IBT-012 — Contract reference
    ADD COLUMN IF NOT EXISTS contract_reference  VARCHAR(255),

    -- IBT-013 — Purchase order reference
    ADD COLUMN IF NOT EXISTS purchase_order_ref  VARCHAR(255),

    -- IBT-022 — Invoice note
    ADD COLUMN IF NOT EXISTS invoice_note        TEXT,

    -- IBT-007 — Tax point date
    ADD COLUMN IF NOT EXISTS tax_point_date      DATE,

    -- ── Seller Fields ──────────────────────────────────────────────

    -- IBT-027 — Seller name (already exists)
    -- IBT-031 — Seller VATIN (already exists as seller_vatin)

    -- IBT-028 — Seller trading name
    ADD COLUMN IF NOT EXISTS seller_trading_name VARCHAR(255),

    -- IBT-032 — Seller TIN (for sellers without TRN)
    ADD COLUMN IF NOT EXISTS seller_tin          VARCHAR(50),

    -- IBT-033 — Seller additional legal information
    ADD COLUMN IF NOT EXISTS seller_legal_info   TEXT,

    -- IBG-05 — Seller postal address
    ADD COLUMN IF NOT EXISTS seller_address_line1 VARCHAR(255),
    ADD COLUMN IF NOT EXISTS seller_address_line2 VARCHAR(255),
    ADD COLUMN IF NOT EXISTS seller_address_line3 VARCHAR(255),
    ADD COLUMN IF NOT EXISTS seller_city          VARCHAR(100),
    ADD COLUMN IF NOT EXISTS seller_post_code     VARCHAR(20),
    ADD COLUMN IF NOT EXISTS seller_country_subdivision VARCHAR(100),
    ADD COLUMN IF NOT EXISTS seller_country_code  VARCHAR(2) DEFAULT 'OM',

    -- IBG-06 — Seller contact
    ADD COLUMN IF NOT EXISTS seller_contact_name  VARCHAR(255),
    ADD COLUMN IF NOT EXISTS seller_contact_phone VARCHAR(50),
    ADD COLUMN IF NOT EXISTS seller_contact_email VARCHAR(255),

    -- BTOM-004 — Seller UUID (B2C only)
    ADD COLUMN IF NOT EXISTS seller_uuid          VARCHAR(36),

    -- BGOM-01 — Third party
    ADD COLUMN IF NOT EXISTS third_party_name     VARCHAR(255),
    ADD COLUMN IF NOT EXISTS third_party_vatin    VARCHAR(20),

    -- ── Buyer Fields ───────────────────────────────────────────────

    -- IBT-044 — Buyer name (already exists as buyer_name)
    -- IBT-049 — Buyer VATIN (already exists as buyer_vatin)

    -- IBT-048 — Buyer TRN
    ADD COLUMN IF NOT EXISTS buyer_trn            VARCHAR(50),

    -- IBG-08 — Buyer postal address
    ADD COLUMN IF NOT EXISTS buyer_address_line1  VARCHAR(255),
    ADD COLUMN IF NOT EXISTS buyer_address_line2  VARCHAR(255),
    ADD COLUMN IF NOT EXISTS buyer_address_line3  VARCHAR(255),
    ADD COLUMN IF NOT EXISTS buyer_city           VARCHAR(100),
    ADD COLUMN IF NOT EXISTS buyer_post_code      VARCHAR(20),
    ADD COLUMN IF NOT EXISTS buyer_country_subdivision VARCHAR(100),
    ADD COLUMN IF NOT EXISTS buyer_country_code   VARCHAR(2),

    -- IBG-09 — Buyer contact
    ADD COLUMN IF NOT EXISTS buyer_contact_name   VARCHAR(255),
    ADD COLUMN IF NOT EXISTS buyer_contact_phone  VARCHAR(50),
    ADD COLUMN IF NOT EXISTS buyer_contact_email  VARCHAR(255),

    -- ── Preceding Invoice (Credit Note) ────────────────────────────

    -- IBT-025 — Preceding invoice number (mandatory for type 381)
    ADD COLUMN IF NOT EXISTS preceding_invoice_number VARCHAR(100),

    -- IBT-026 — Preceding invoice date
    ADD COLUMN IF NOT EXISTS preceding_invoice_date   DATE,

    -- BTOM-032 — Credit note reason code
    ADD COLUMN IF NOT EXISTS preceding_reason_code    VARCHAR(50),

    -- BTOM-031 — Preceding invoice UUID
    ADD COLUMN IF NOT EXISTS preceding_invoice_uuid   VARCHAR(36),

    -- ── Delivery Fields ─────────────────────────────────────────────

    -- IBT-072 — Actual delivery date
    ADD COLUMN IF NOT EXISTS actual_delivery_date     DATE,

    -- IBT-070 — Deliver to party name
    ADD COLUMN IF NOT EXISTS deliver_to_party_name    VARCHAR(255),

    -- IBG-15 — Delivery address
    ADD COLUMN IF NOT EXISTS delivery_address_line1   VARCHAR(255),
    ADD COLUMN IF NOT EXISTS delivery_address_line2   VARCHAR(255),
    ADD COLUMN IF NOT EXISTS delivery_address_line3   VARCHAR(255),
    ADD COLUMN IF NOT EXISTS delivery_city            VARCHAR(100),
    ADD COLUMN IF NOT EXISTS delivery_post_code       VARCHAR(20),
    ADD COLUMN IF NOT EXISTS delivery_country_code    VARCHAR(2),

    -- IBG-14 — Invoicing period
    ADD COLUMN IF NOT EXISTS invoice_period_start_date DATE,
    ADD COLUMN IF NOT EXISTS invoice_period_end_date   DATE,

    -- ── Oman Specific Fields ────────────────────────────────────────

    -- BTOM-021 — Customs declaration number (bayan)
    ADD COLUMN IF NOT EXISTS customs_declaration_number VARCHAR(100),

    -- BTOM-020 — Import date
    ADD COLUMN IF NOT EXISTS import_date               DATE,

    -- BTOM-022 — Incoterms
    ADD COLUMN IF NOT EXISTS incoterms                 VARCHAR(10),

    -- ── Payment Fields ──────────────────────────────────────────────

    -- IBT-081 — Payment means code
    ADD COLUMN IF NOT EXISTS payment_means_code        VARCHAR(10),

    -- IBT-084 — Payment account ID (IBAN)
    ADD COLUMN IF NOT EXISTS payment_account_id        VARCHAR(100),

    -- IBT-085 — Payment account name
    ADD COLUMN IF NOT EXISTS payment_account_name      VARCHAR(255),

    -- IBT-020 — Payment terms text
    ADD COLUMN IF NOT EXISTS payment_terms             TEXT,

    -- ── Calculated Totals (computed by C2 from line items) ──────────

    -- IBT-106 — Sum of line net amounts
    ADD COLUMN IF NOT EXISTS sum_of_line_net_amounts   DECIMAL(18,3),

    -- IBT-107 — Sum of document level allowances
    ADD COLUMN IF NOT EXISTS sum_of_allowances         DECIMAL(18,3),

    -- IBT-108 — Sum of document level charges
    ADD COLUMN IF NOT EXISTS sum_of_charges            DECIMAL(18,3),

    -- IBT-109 — Invoice total without TAX
    ADD COLUMN IF NOT EXISTS total_amount_without_tax  DECIMAL(18,3),

    -- IBT-110 — Invoice total TAX amount
    ADD COLUMN IF NOT EXISTS total_tax_amount          DECIMAL(18,3),

    -- IBT-112 — Invoice total with TAX
    ADD COLUMN IF NOT EXISTS total_amount_with_tax     DECIMAL(18,3),

    -- IBT-115 — Amount due for payment
    ADD COLUMN IF NOT EXISTS amount_due_for_payment    DECIMAL(18,3),

    -- ── C2 Generated Fields ─────────────────────────────────────────

    -- BTOM-002 — Invoice UUID v5 (computed by C2)
    ADD COLUMN IF NOT EXISTS invoice_uuid_v5           VARCHAR(36),

    -- TDD UUID (UUIDv4, generated by C2)
    ADD COLUMN IF NOT EXISTS tdd_uuid                  VARCHAR(36),

    -- MinIO object keys (filled after C2 stores files)
    ADD COLUMN IF NOT EXISTS minio_xml_key             VARCHAR(500),
    ADD COLUMN IF NOT EXISTS minio_qr_key              VARCHAR(500),
    ADD COLUMN IF NOT EXISTS minio_tdd_key             VARCHAR(500);


-- ───────────────────────────────────────────────────────────────────
-- SECTION 2 — Create invoice_lines table
-- IBG-25 — INVOICE LINE (cardinality 1..n)
-- ───────────────────────────────────────────────────────────────────

CREATE TABLE invoice_lines (

    -- Internal primary key
                               id                      BIGSERIAL           PRIMARY KEY,

    -- Link back to parent invoice
    -- IBT-001 / invoice_uuid used as FK
                               invoice_uuid            VARCHAR(36)         NOT NULL,

    -- IBT-126 — Invoice line identifier
    -- Unique within the invoice (1, 2, 3...)
                               line_id                 VARCHAR(50)         NOT NULL,

    -- IBT-127 — Invoice line note (optional)
                               line_note               TEXT,

    -- IBT-129 — Invoiced quantity (mandatory)
                               quantity                DECIMAL(18,3)       NOT NULL,

    -- IBT-130 — Unit of measure code (mandatory)
    -- e.g. EA (each), HUR (hour), DAY (day), KGM (kilogram)
                               unit_code               VARCHAR(10)         NOT NULL,

    -- IBT-131 — Line net amount (calculated by C2: quantity × unit_price)
                               line_net_amount         DECIMAL(18,3)       NOT NULL,

    -- IBG-29 PRICE DETAILS
    -- IBT-146 — Item net price (mandatory)
                               unit_price              DECIMAL(18,3)       NOT NULL,

    -- IBT-147 — Item price discount (optional)
                               price_discount          DECIMAL(18,3),

    -- IBT-148 — Item gross price (optional)
                               gross_price             DECIMAL(18,3),

    -- IBG-30 LINE VAT INFORMATION
    -- IBT-151 — VAT category code (mandatory)
    -- S=standard 5%, Z=zero 0%, E=exempt, AE=reverse charge, O=outside scope
                               vat_category_code       VARCHAR(5)          NOT NULL,

    -- IBT-152 — VAT rate percentage (conditional)
    -- Required when category is S or Z
                               vat_rate                DECIMAL(5,2),

    -- IBT-152 calculated — VAT amount for this line (computed by C2)
                               vat_amount              DECIMAL(18,3),

    -- IBT-185 — VAT exemption reason text (conditional — required for E)
                               vat_exemption_reason_text   TEXT,

    -- IBT-186 — VAT exemption reason code (conditional — required for E)
                               vat_exemption_reason_code   VARCHAR(50),

    -- IBG-31 ITEM INFORMATION
    -- IBT-153 — Item name (mandatory)
                               item_name               VARCHAR(500)        NOT NULL,

    -- IBT-154 — Item description (optional)
                               item_description        TEXT,

    -- BTOM-019 — Item type: GOODS or SERVICES (optional)
                               item_type               VARCHAR(20),

    -- IBT-155 — Seller's item identifier (optional)
                               seller_item_id          VARCHAR(100),

    -- IBG-26 LINE PERIOD (optional)
                               line_period_start_date  DATE,
                               line_period_end_date    DATE,

    -- IBT-132 — Purchase order line reference (optional)
                               purchase_order_line_ref VARCHAR(100),

    -- BGOM-04 — Line amounts in OMR
    -- BTOM-017 — Line amount in OMR (calculated)
                               line_amount_omr         DECIMAL(18,3),

    -- BTOM-016 — VAT line amount in OMR (calculated)
                               vat_amount_omr          DECIMAL(18,3),

    -- Timestamps
                               created_at              TIMESTAMP           NOT NULL DEFAULT NOW(),

    -- Foreign key constraint to invoices table
                               CONSTRAINT fk_invoice_lines_invoice
                                   FOREIGN KEY (invoice_uuid)
                                       REFERENCES invoices(invoice_uuid)
                                       ON DELETE CASCADE
);

-- ───────────────────────────────────────────────────────────────────
-- SECTION 3 — Create invoice_vat_breakdown table
-- IBG-23 — VAT BREAKDOWN (cardinality 1..n)
-- One row per VAT category used in the invoice
-- ───────────────────────────────────────────────────────────────────

CREATE TABLE invoice_vat_breakdown (

                                       id                      BIGSERIAL           PRIMARY KEY,
                                       invoice_uuid            VARCHAR(36)         NOT NULL,

    -- IBT-118 — VAT category code (S/Z/E/AE/O)
                                       vat_category_code       VARCHAR(5)          NOT NULL,

    -- IBT-119 — VAT rate
                                       vat_rate                DECIMAL(5,2),

    -- IBT-116 — VAT category taxable amount
                                       taxable_amount          DECIMAL(18,3)       NOT NULL,

    -- IBT-117 — VAT category tax amount
                                       tax_amount              DECIMAL(18,3)       NOT NULL,

    -- IBT-120 — Exemption reason text
                                       exemption_reason_text   TEXT,

    -- IBT-121 — Exemption reason code
                                       exemption_reason_code   VARCHAR(50),

                                       CONSTRAINT fk_vat_breakdown_invoice
                                           FOREIGN KEY (invoice_uuid)
                                               REFERENCES invoices(invoice_uuid)
                                               ON DELETE CASCADE
);

-- ───────────────────────────────────────────────────────────────────
-- SECTION 4 — Indexes
-- ───────────────────────────────────────────────────────────────────

-- invoice_lines indexes
CREATE INDEX idx_invoice_lines_invoice_uuid
    ON invoice_lines(invoice_uuid);

CREATE INDEX idx_invoice_lines_vat_category
    ON invoice_lines(vat_category_code);

-- invoice_vat_breakdown indexes
CREATE INDEX idx_vat_breakdown_invoice_uuid
    ON invoice_vat_breakdown(invoice_uuid);

-- Additional invoices table indexes for new columns
CREATE INDEX idx_invoices_transaction_type
    ON invoices(transaction_type);

CREATE INDEX idx_invoices_issue_date
    ON invoices(issue_date);

CREATE INDEX idx_invoices_invoice_type
    ON invoices(invoice_type_code);