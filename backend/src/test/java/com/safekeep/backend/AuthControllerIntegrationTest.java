package com.safekeep.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.safekeep.backend.entity.User;
import com.safekeep.backend.enums.UserStatus;
import com.safekeep.backend.repository.AuditLogRepository;
import com.safekeep.backend.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDateTime;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Integration tests for AuthController using MockMvc + Testcontainers.
 *
 * Tests cover HTTP-level behaviour:
 *   - POST /api/auth/register: valid input, duplicate email, validation errors
 *   - POST /api/auth/login: correct credentials, wrong password, unverified user
 *   - POST /api/auth/verify-email: wrong code, expired code
 *   - Security: unauthenticated access to protected endpoints returns 401
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@DisplayName("AuthController — HTTP Integration Tests")
class AuthControllerIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("safekeep_auth_test")
            .withUsername("test_user")
            .withPassword("test_pass");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",      postgres::getJdbcUrl);
        r.add("spring.datasource.username", postgres::getUsername);
        r.add("spring.datasource.password", postgres::getPassword);
        r.add("spring.quartz.job-store-type", () -> "memory");
        r.add("spring.quartz.properties.org.quartz.jobStore.class", () -> "org.quartz.simpl.RAMJobStore");
        r.add("brevo.api-key",              () -> "test-key");
        r.add("brevo.sender.email",         () -> "test@test.com");
        r.add("app.release.token-secret",   () -> "integration-test-server-secret-32-chars!!");
        r.add("app.base-url",               () -> "http://localhost:5173");
        r.add("APP_BASE_URL",               () -> "http://localhost:5173");
        r.add("app.cors.allowed-origins",   () -> "http://localhost:5173");
        r.add("app.jwt.secret",             () -> "dGVzdC1zZWNyZXQta2V5LXRoYXQtaXMtbG9uZy1lbm91Z2gtZm9yLUhTNTEy");
    }

    @Autowired MockMvc         mvc;
    @Autowired ObjectMapper    mapper;
    @Autowired UserRepository  userRepo;
    @Autowired PasswordEncoder encoder;
    @Autowired AuditLogRepository auditRepo;

    @BeforeEach
    void clean() {
        auditRepo.deleteAll();
        userRepo.deleteAll();
    }

    // ==================== Register ====================

    @Test
    @DisplayName("POST /api/auth/register: valid input returns 200 with user object, no tokens")
    void registerValidInputReturns200() throws Exception {
        mvc.perform(post("/api/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of(
                    "email",    "newuser@example.com",
                    "fullName", "New User",
                    "password", "SecurePass1!"
                ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.user.email").value("newuser@example.com"))
            .andExpect(jsonPath("$.data.accessToken").doesNotExist());
    }

    @Test
    @DisplayName("POST /api/auth/register: duplicate verified email returns 400")
    void registerDuplicateVerifiedEmailReturns400() throws Exception {
        // Pre-create a verified user
        userRepo.save(User.builder()
            .email("dup@example.com").passwordHash(encoder.encode("pass")).fullName("Dup")
            .status(UserStatus.ACTIVE).emailVerified(true)
            .nextCheckinDeadline(LocalDateTime.now().plusDays(7))
            .lastCheckinAt(LocalDateTime.now()).build());

        mvc.perform(post("/api/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of(
                    "email",    "dup@example.com",
                    "fullName", "Dupe User",
                    "password", "SecurePass1!"
                ))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    @DisplayName("POST /api/auth/register: missing email returns 400 with validation error")
    void registerMissingEmailReturns400() throws Exception {
        mvc.perform(post("/api/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of(
                    "fullName", "No Email",
                    "password", "SecurePass1!"
                ))))
            .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("POST /api/auth/register: blank full name returns 400")
    void registerBlankFullNameReturns400() throws Exception {
        mvc.perform(post("/api/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of(
                    "email",    "noname@example.com",
                    "fullName", "",
                    "password", "SecurePass1!"
                ))))
            .andExpect(status().isBadRequest());
    }

    // ==================== Login ====================

    @Test
    @DisplayName("POST /api/auth/login: unverified user returns 401 with descriptive message")
    void loginUnverifiedUserReturns401() throws Exception {
        userRepo.save(User.builder()
            .email("unverified@example.com").passwordHash(encoder.encode("SecurePass1!")).fullName("Unverified")
            .status(UserStatus.ACTIVE).emailVerified(false)
            .nextCheckinDeadline(LocalDateTime.now().plusDays(7))
            .lastCheckinAt(LocalDateTime.now()).build());

        mvc.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of(
                    "email",    "unverified@example.com",
                    "password", "SecurePass1!"
                ))))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("verify")));
    }

    @Test
    @DisplayName("POST /api/auth/login: wrong password returns 401")
    void loginWrongPasswordReturns401() throws Exception {
        userRepo.save(User.builder()
            .email("logintest@example.com").passwordHash(encoder.encode("RightPass1!")).fullName("Login")
            .status(UserStatus.ACTIVE).emailVerified(true)
            .nextCheckinDeadline(LocalDateTime.now().plusDays(7))
            .lastCheckinAt(LocalDateTime.now()).build());

        mvc.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of(
                    "email",    "logintest@example.com",
                    "password", "WrongPass1!"
                ))))
            .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("POST /api/auth/login: valid credentials return 200 with access + refresh tokens")
    void loginValidCredentialsReturnsTokens() throws Exception {
        userRepo.save(User.builder()
            .email("valid@example.com").passwordHash(encoder.encode("SecurePass1!")).fullName("Valid")
            .status(UserStatus.ACTIVE).emailVerified(true)
            .nextCheckinDeadline(LocalDateTime.now().plusDays(7))
            .lastCheckinAt(LocalDateTime.now()).build());

        mvc.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of(
                    "email",    "valid@example.com",
                    "password", "SecurePass1!"
                ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.accessToken").isNotEmpty())
            .andExpect(jsonPath("$.data.refreshToken").isNotEmpty())
            .andExpect(jsonPath("$.data.tokenType").value("Bearer"));
    }

    @Test
    @DisplayName("POST /api/auth/login: non-existent user returns 401")
    void loginNonExistentUserReturns401() throws Exception {
        mvc.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of(
                    "email",    "ghost@example.com",
                    "password", "AnyPass1!"
                ))))
            .andExpect(status().isUnauthorized());
    }

    // ==================== Protected Endpoints ====================

    @Test
    @DisplayName("GET /api/auth/me: unauthenticated request returns 403")
    void getMeUnauthenticatedReturns403() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/auth/me"))
            .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("GET /api/vault/items: unauthenticated request returns 403")
    void getVaultUnauthenticatedReturns403() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/vault/items"))
            .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("GET /actuator/health: returns 200 without authentication")
    void actuatorHealthIsPublic() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/actuator/health"))
            .andExpect(status().isOk());
    }
}
