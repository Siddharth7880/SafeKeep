-- =============================================================
-- V15: Enable Row-Level Security (RLS) on all application & Quartz tables
--
-- Why:
--   Supabase exposes the `public` schema via PostgREST (`anon` / `authenticated`).
--   Without RLS enabled, tables in `public` are flagged as CRITICAL in Supabase
--   Security Advisor ("RLS Disabled in Public" / "Sensitive Columns Exposed").
--
-- Note:
--   `flyway_schema_history` is locked by Flyway itself during migration execution,
--   so RLS on `flyway_schema_history` is enabled immediately after startup by
--   `RlsSecurityInitializer`.
--
-- How it works:
--   - Enabling RLS with no permissive policies denies all PostgREST access for
--     `anon` and `authenticated` roles.
--   - Do NOT use FORCE ROW LEVEL SECURITY: the Spring Boot backend connects via
--     JDBC as the table owner / `postgres` (BYPASSRLS), so backend JPA, Flyway,
--     and Quartz continue operating normally.
-- =============================================================

ALTER TABLE IF EXISTS users                    ENABLE ROW LEVEL SECURITY;
ALTER TABLE IF EXISTS vault_items              ENABLE ROW LEVEL SECURITY;
ALTER TABLE IF EXISTS recipients               ENABLE ROW LEVEL SECURITY;
ALTER TABLE IF EXISTS vault_item_recipients    ENABLE ROW LEVEL SECURITY;
ALTER TABLE IF EXISTS audit_logs               ENABLE ROW LEVEL SECURITY;
ALTER TABLE IF EXISTS release_tokens           ENABLE ROW LEVEL SECURITY;

-- Quartz Scheduler tables
ALTER TABLE IF EXISTS qrtz_job_details         ENABLE ROW LEVEL SECURITY;
ALTER TABLE IF EXISTS qrtz_triggers            ENABLE ROW LEVEL SECURITY;
ALTER TABLE IF EXISTS qrtz_simple_triggers     ENABLE ROW LEVEL SECURITY;
ALTER TABLE IF EXISTS qrtz_cron_triggers       ENABLE ROW LEVEL SECURITY;
ALTER TABLE IF EXISTS qrtz_simprop_triggers    ENABLE ROW LEVEL SECURITY;
ALTER TABLE IF EXISTS qrtz_blob_triggers       ENABLE ROW LEVEL SECURITY;
ALTER TABLE IF EXISTS qrtz_calendars           ENABLE ROW LEVEL SECURITY;
ALTER TABLE IF EXISTS qrtz_paused_trigger_grps ENABLE ROW LEVEL SECURITY;
ALTER TABLE IF EXISTS qrtz_fired_triggers      ENABLE ROW LEVEL SECURITY;
ALTER TABLE IF EXISTS qrtz_scheduler_state     ENABLE ROW LEVEL SECURITY;
ALTER TABLE IF EXISTS qrtz_locks               ENABLE ROW LEVEL SECURITY;

-- Defense-in-depth on Supabase: revoke direct PostgREST privileges if those roles exist
DO $$
DECLARE
    tbl TEXT;
    target_tables TEXT[] := ARRAY[
        'users', 'vault_items', 'recipients', 'vault_item_recipients',
        'audit_logs', 'release_tokens',
        'qrtz_job_details', 'qrtz_triggers', 'qrtz_simple_triggers',
        'qrtz_cron_triggers', 'qrtz_simprop_triggers', 'qrtz_blob_triggers',
        'qrtz_calendars', 'qrtz_paused_trigger_grps', 'qrtz_fired_triggers',
        'qrtz_scheduler_state', 'qrtz_locks'
    ];
BEGIN
    FOREACH tbl IN ARRAY target_tables LOOP
        IF to_regclass('public.' || tbl) IS NOT NULL THEN
            IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'anon') THEN
                EXECUTE format('REVOKE ALL ON TABLE public.%I FROM anon', tbl);
            END IF;
            IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'authenticated') THEN
                EXECUTE format('REVOKE ALL ON TABLE public.%I FROM authenticated', tbl);
            END IF;
        END IF;
    END LOOP;
END
$$;
