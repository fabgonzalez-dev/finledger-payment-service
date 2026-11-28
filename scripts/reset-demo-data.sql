-- Run only against the synthetic local demo with the application stopped.
-- Explicit session opt-in: PGOPTIONS='-c finledger.allow_demo_reset=on'.
BEGIN;

DO $reset$
BEGIN
    IF current_setting('finledger.allow_demo_reset', true) IS DISTINCT FROM 'on' THEN
        RAISE EXCEPTION 'Demo reset requires finledger.allow_demo_reset=on'
            USING ERRCODE = '42501';
    END IF;
    IF to_regclass('public.flyway_schema_history') IS NULL THEN
        RAISE EXCEPTION 'Demo reset requires the local demo seed migration';
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM public.flyway_schema_history
        WHERE version = '3' AND script = 'V3__seed_demo_accounts.sql' AND success
    ) THEN
        RAISE EXCEPTION 'Demo reset requires the local demo seed migration';
    END IF;
END;
$reset$;

LOCK TABLE accounts, payments IN EXCLUSIVE MODE;

DELETE FROM payments
WHERE account_id IN (
    '10000000-0000-4000-8000-000000000001',
    '10000000-0000-4000-8000-000000000002',
    '10000000-0000-4000-8000-000000000003',
    '10000000-0000-4000-8000-000000000004',
    '10000000-0000-4000-8000-000000000005'
);

INSERT INTO accounts (id, account_number, customer_name, balance, currency, status, created_at, updated_at)
VALUES
    ('10000000-0000-4000-8000-000000000001', 'ACC-1001', 'Alex Morgan', 1000.00, 'USD', 'ACTIVE',
     '2026-11-26 00:00:00+00', '2026-11-26 00:00:00+00'),
    ('10000000-0000-4000-8000-000000000002', 'ACC-1002', 'Jordan Miller', 5000.00, 'USD', 'ACTIVE',
     '2026-11-26 00:00:00+00', '2026-11-26 00:00:00+00'),
    ('10000000-0000-4000-8000-000000000003', 'ACC-1003', 'Taylor Reed', 125.00, 'USD', 'ACTIVE',
     '2026-11-26 00:00:00+00', '2026-11-26 00:00:00+00'),
    ('10000000-0000-4000-8000-000000000004', 'ACC-1004', 'Casey Parker', 2500.00, 'USD', 'FROZEN',
     '2026-11-26 00:00:00+00', '2026-11-26 00:00:00+00'),
    ('10000000-0000-4000-8000-000000000005', 'ACC-1005', 'Morgan Ellis', 1500.00, 'EUR', 'ACTIVE',
     '2026-11-26 00:00:00+00', '2026-11-26 00:00:00+00')
ON CONFLICT (id) DO UPDATE SET
    account_number = EXCLUDED.account_number,
    customer_name = EXCLUDED.customer_name,
    balance = EXCLUDED.balance,
    currency = EXCLUDED.currency,
    status = EXCLUDED.status,
    created_at = EXCLUDED.created_at,
    updated_at = EXCLUDED.updated_at;

COMMIT;
