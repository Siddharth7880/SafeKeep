package com.safekeep.backend.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Statement;

/**
 * Enables Row-Level Security on `flyway_schema_history` after Flyway has
 * finished running migrations and released its lock on that table.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class RlsSecurityInitializer {

    private final DataSource dataSource;

    @EventListener(ApplicationReadyEvent.class)
    public void ensureFlywayHistoryRls() {
        try (Connection conn = dataSource.getConnection()) {
            DatabaseMetaData meta = conn.getMetaData();
            String dbProduct = meta.getDatabaseProductName();
            if (dbProduct == null || !dbProduct.toLowerCase().contains("postgresql")) {
                return;
            }

            try (Statement stmt = conn.createStatement()) {
                stmt.execute("ALTER TABLE IF EXISTS public.flyway_schema_history ENABLE ROW LEVEL SECURITY");
                stmt.execute("""
                    DO $$
                    BEGIN
                        IF to_regclass('public.flyway_schema_history') IS NOT NULL THEN
                            IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'anon') THEN
                                REVOKE ALL ON TABLE public.flyway_schema_history FROM anon;
                            END IF;
                            IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'authenticated') THEN
                                REVOKE ALL ON TABLE public.flyway_schema_history FROM authenticated;
                            END IF;
                        END IF;
                    END
                    $$;
                """);
            }
            log.info("Verified Row-Level Security is enabled on flyway_schema_history");
        } catch (Exception e) {
            log.warn("Could not enforce RLS on flyway_schema_history: {}", e.getMessage());
        }
    }
}
