package com.safekeep.backend.config;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Arrays;

/**
 * Validates critical cryptographic secrets at startup.
 * Prevents deploying to production with the public dev fallback keys.
 */
@Component
@Slf4j
public class ProductionSecretValidator {

    private static final String DEFAULT_JWT_SECRET =
            "dGhpcyBpcyBhIGRldi1vbmx5IHNlY3JldCBrZXkgdGhhdCBtdXN0IGJlIGNoYW5nZWQgaW4gcHJvZHVjdGlvbiEhIQ==";
    private static final String DEFAULT_RELEASE_SECRET =
            "local-dev-release-token-secret-change-in-prod";

    private final Environment environment;

    @Value("${app.jwt.secret}")
    private String jwtSecret;

    @Value("${app.release.token-secret}")
    private String releaseTokenSecret;

    @Value("${app.security.require-prod-secrets:false}")
    private boolean requireProdSecrets;

    public ProductionSecretValidator(Environment environment) {
        this.environment = environment;
    }

    @PostConstruct
    public void validateSecrets() {
        boolean isProdProfile = Arrays.stream(environment.getActiveProfiles())
                .anyMatch(p -> p.equalsIgnoreCase("prod") || p.equalsIgnoreCase("production"));
        boolean enforce = requireProdSecrets || isProdProfile;

        boolean jwtUsingDefault = jwtSecret == null || jwtSecret.isBlank() || DEFAULT_JWT_SECRET.equals(jwtSecret);
        boolean releaseUsingDefault = releaseTokenSecret == null || releaseTokenSecret.isBlank()
                || DEFAULT_RELEASE_SECRET.equals(releaseTokenSecret);

        if (jwtUsingDefault) {
            if (enforce) {
                throw new IllegalStateException(
                        "SECURITY ERROR: JWT_SECRET must be set to a strong production secret when running in production.");
            }
            log.warn("SECURITY WARNING: Using default dev JWT_SECRET. Set JWT_SECRET before deploying to production!");
        }

        if (releaseUsingDefault) {
            if (enforce) {
                throw new IllegalStateException(
                        "SECURITY ERROR: RELEASE_TOKEN_SECRET must be set to a strong production secret when running in production.");
            }
            log.warn("SECURITY WARNING: Using default dev RELEASE_TOKEN_SECRET. Set RELEASE_TOKEN_SECRET before deploying to production!");
        }
    }
}
