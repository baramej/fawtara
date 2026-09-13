-- Baramej admin client — used for internal API calls and admin portal
-- API key will be generated manually on first deploy via:
--   POST /api/v1/admin/bootstrap (see below) or via direct DB insert
INSERT INTO clients (
    client_id, company_name, cr_number, vatin,
    participant_scheme, participant_id,
    contact_email, status, smp_registered, onboarded_by
) VALUES (
             'baramej-admin-000',
             'Baramej Business and Digital Technology Center LLC',
             '1332489',
             'BARAMEJ_ADMIN',   -- special sentinel value
             '0242',
             '0242:001182',
             'admin@baramej.om',
             'ACTIVE',
             true,
             'system'
         ) ON CONFLICT DO NOTHING;