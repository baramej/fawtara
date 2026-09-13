-- Client / Tenant table
CREATE TABLE clients (
                         id                  BIGSERIAL PRIMARY KEY,
                         client_id           VARCHAR(36)  NOT NULL UNIQUE,  -- UUID, public identifier
                         company_name        VARCHAR(255) NOT NULL,
                         company_name_ar     VARCHAR(255),
                         cr_number           VARCHAR(50)  NOT NULL UNIQUE,
                         vatin               VARCHAR(20)  NOT NULL UNIQUE,  -- OM + 10 digits
                         participant_scheme  VARCHAR(20)  NOT NULL DEFAULT '0230',
                         participant_id      VARCHAR(100) NOT NULL UNIQUE,  -- e.g. 0230:OM1234567890
                         contact_email       VARCHAR(255) NOT NULL,
                         contact_phone       VARCHAR(50),
                         contact_name        VARCHAR(255),
                         status              VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
                         smp_registered      BOOLEAN      NOT NULL DEFAULT FALSE,
                         smp_registered_at   TIMESTAMP,
                         onboarded_at        TIMESTAMP    NOT NULL DEFAULT NOW(),
                         onboarded_by        VARCHAR(100),
                         notes               TEXT,
                         CONSTRAINT clients_status_check CHECK (status IN ('ACTIVE','SUSPENDED','PENDING','OFFBOARDED'))
);

-- API Keys table
CREATE TABLE api_keys (
                          id            BIGSERIAL PRIMARY KEY,
                          key_id        VARCHAR(36)  NOT NULL UNIQUE,
                          key_hash      VARCHAR(128) NOT NULL UNIQUE,  -- SHA-256 hash — never store plaintext
                          key_prefix    VARCHAR(12)  NOT NULL,          -- e.g. fwt_live_abc1 shown in UI
                          client_id     VARCHAR(36)  NOT NULL REFERENCES clients(client_id),
                          environment   VARCHAR(10)  NOT NULL DEFAULT 'PRODUCTION',
                          status        VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
                          created_at    TIMESTAMP    NOT NULL DEFAULT NOW(),
                          last_used_at  TIMESTAMP,
                          expires_at    TIMESTAMP,
                          created_by    VARCHAR(100),
                          CONSTRAINT api_keys_env_check    CHECK (environment IN ('PRODUCTION','SANDBOX')),
                          CONSTRAINT api_keys_status_check CHECK (status IN ('ACTIVE','REVOKED'))
);

-- Indexes
CREATE INDEX idx_clients_vatin      ON clients(vatin);
CREATE INDEX idx_clients_status     ON clients(status);
CREATE INDEX idx_api_keys_key_hash  ON api_keys(key_hash);
CREATE INDEX idx_api_keys_client_id ON api_keys(client_id);

-- Add client_id FK to invoices table
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS client_id VARCHAR(36);
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS environment VARCHAR(10) DEFAULT 'PRODUCTION';
CREATE INDEX idx_invoices_client_id ON invoices(client_id);