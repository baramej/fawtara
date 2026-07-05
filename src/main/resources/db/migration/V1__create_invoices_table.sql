CREATE TABLE invoices (
                          id                      BIGSERIAL PRIMARY KEY,
                          invoice_uuid            VARCHAR(36)     NOT NULL UNIQUE,
                          invoice_number          VARCHAR(100)    NOT NULL,
                          company_vatin           VARCHAR(20)     NOT NULL,
                          seller_name             VARCHAR(255)    NOT NULL,
                          seller_vatin            VARCHAR(20)     NOT NULL,
                          buyer_vatin             VARCHAR(20),
                          buyer_name              VARCHAR(255),
                          invoice_type_code       VARCHAR(10)     NOT NULL,
                          issue_date              DATE            NOT NULL,
                          total_amount_with_tax   DECIMAL(18,2)   NOT NULL,
                          total_tax_amount        DECIMAL(18,2)   NOT NULL,
                          tax_category            VARCHAR(5)      NOT NULL,
                          status                  VARCHAR(50)     NOT NULL DEFAULT 'QUEUED',
                          clearance_id            VARCHAR(255),
                          minio_xml_key           VARCHAR(500),
                          minio_qr_key            VARCHAR(500),
                          error_detail            TEXT,
                          created_at              TIMESTAMP       NOT NULL DEFAULT NOW(),
                          updated_at              TIMESTAMP       NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_invoices_uuid
    ON invoices(invoice_uuid);

CREATE INDEX idx_invoices_company_vatin
    ON invoices(company_vatin);

CREATE INDEX idx_invoices_status
    ON invoices(status);

CREATE INDEX idx_invoices_company_status
    ON invoices(company_vatin, status);

CREATE TABLE audit_log (
                           id              BIGSERIAL PRIMARY KEY,
                           invoice_uuid    VARCHAR(36)     NOT NULL,
                           from_status     VARCHAR(50),
                           to_status       VARCHAR(50)     NOT NULL,
                           changed_by      VARCHAR(100),
                           detail          TEXT,
                           created_at      TIMESTAMP       NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_audit_invoice_uuid
    ON audit_log(invoice_uuid);