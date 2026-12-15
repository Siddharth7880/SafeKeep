package com.safekeep.backend.config;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Normalizes `spring.datasource.url` before HikariCP and Flyway initialize.
 * - Trims accidental leading/trailing whitespace from copied env vars.
 * - Converts `postgres://...` or `postgresql://...` URIs (Render/Supabase format)
 *   into `jdbc:postgresql://...` so JDBC never fails with "URL must start with 'jdbc'".
 */
public class JdbcUrlEnvironmentPostProcessor implements EnvironmentPostProcessor {

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String rawUrl = environment.getProperty("spring.datasource.url");
        if (rawUrl == null || rawUrl.isBlank()) {
            return;
        }

        String trimmed = rawUrl.trim();
        Map<String, Object> overrides = new HashMap<>();

        if (trimmed.startsWith("jdbc:")) {
            if (!trimmed.equals(rawUrl)) {
                overrides.put("spring.datasource.url", trimmed);
            }
        } else if (trimmed.startsWith("postgres://") || trimmed.startsWith("postgresql://")) {
            try {
                URI uri = URI.create(trimmed);
                StringBuilder jdbc = new StringBuilder("jdbc:postgresql://");
                if (uri.getHost() != null) {
                    jdbc.append(uri.getHost());
                }
                if (uri.getPort() > 0) {
                    jdbc.append(':').append(uri.getPort());
                }
                if (uri.getRawPath() != null) {
                    jdbc.append(uri.getRawPath());
                }
                if (uri.getRawQuery() != null) {
                    jdbc.append('?').append(uri.getRawQuery());
                }
                overrides.put("spring.datasource.url", jdbc.toString());

                String userInfo = uri.getRawUserInfo();
                if (userInfo != null && !userInfo.isBlank()) {
                    int colon = userInfo.indexOf(':');
                    if (colon > 0) {
                        overrides.put("spring.datasource.username",
                                URLDecoder.decode(userInfo.substring(0, colon), StandardCharsets.UTF_8));
                        overrides.put("spring.datasource.password",
                                URLDecoder.decode(userInfo.substring(colon + 1), StandardCharsets.UTF_8));
                    } else {
                        overrides.put("spring.datasource.username",
                                URLDecoder.decode(userInfo, StandardCharsets.UTF_8));
                    }
                }
            } catch (IllegalArgumentException ignored) {
                // Fall back to simple prefix replacement if URI has unescaped characters
                String normalized = trimmed.replaceFirst("^postgres(?:ql)?://", "jdbc:postgresql://");
                overrides.put("spring.datasource.url", normalized);
            }
        }

        if (!overrides.isEmpty()) {
            environment.getPropertySources().addFirst(new MapPropertySource("jdbcUrlNormalizer", overrides));
        }
    }
}
