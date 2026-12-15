package com.safekeep.backend;

import com.safekeep.backend.dto.request.RegisterRequest;
import com.safekeep.backend.dto.response.AuthResponse;
import com.safekeep.backend.entity.User;
import com.safekeep.backend.enums.UserStatus;
import com.safekeep.backend.repository.UserRepository;
import com.safekeep.backend.scheduler.EmailNotificationService;
import com.safekeep.backend.security.JwtUtil;
import com.safekeep.backend.service.AuditLogService;
import com.safekeep.backend.service.impl.AuthService;
import com.safekeep.backend.util.AesEncryptionUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Pure unit tests for AuthService using Mockito.
 * No Spring context, no database — fast and isolated.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("AuthService — Unit Tests")
class AuthServiceUnitTest {

    @Mock UserRepository          userRepository;
    @Mock PasswordEncoder         passwordEncoder;
    @Mock JwtUtil                 jwtUtil;
    @Mock AuthenticationManager   authenticationManager;
    @Mock UserDetailsService      userDetailsService;
    @Mock AuditLogService         auditLogService;
    @Mock AesEncryptionUtil       aesEncryptionUtil;
    @Mock EmailNotificationService emailNotificationService;

    @InjectMocks AuthService authService;

    @BeforeEach
    void setUp() {
        lenient().when(aesEncryptionUtil.generateSalt()).thenReturn(new byte[32]);
        lenient().when(aesEncryptionUtil.toBase64(any())).thenReturn("base64salt==");
        lenient().when(passwordEncoder.encode(any())).thenReturn("$2a$12$hashedpassword");
    }

    // ==================== Register ====================

    @Test
    @DisplayName("register: new email creates user, triggers verification email, returns no tokens")
    void registerNewEmailCreatesUserAndSendsEmail() {
        when(userRepository.findByEmail("new@example.com")).thenReturn(Optional.empty());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            // Simulate DB assigning an ID
            return User.builder()
                .email(u.getEmail()).fullName(u.getFullName())
                .passwordHash(u.getPasswordHash())
                .encryptedMasterKeySalt(u.getEncryptedMasterKeySalt())
                .emailVerified(false)
                .emailVerificationToken(u.getEmailVerificationToken())
                .emailVerificationTokenExpiry(u.getEmailVerificationTokenExpiry())
                .nextCheckinDeadline(u.getNextCheckinDeadline())
                .lastCheckinAt(u.getLastCheckinAt())
                .status(UserStatus.ACTIVE)
                .build();
        });

        RegisterRequest req = new RegisterRequest();
        req.setEmail("new@example.com");
        req.setFullName("New User");
        req.setPassword("SecurePassword1!");

        AuthResponse response = authService.register(req);

        // Registration should NOT return tokens (user must verify email first)
        assertThat(response.getAccessToken()).isNull();
        assertThat(response.getRefreshToken()).isNull();
        assertThat(response.getUser().getEmail()).isEqualTo("new@example.com");

        // Must trigger verification email
        verify(emailNotificationService).sendVerificationEmail(any(User.class), anyString());
        // Must save the user
        verify(userRepository).save(any(User.class));
    }

    @Test
    @DisplayName("register: duplicate verified email throws IllegalArgumentException")
    void registerDuplicateVerifiedEmailThrows() {
        User existing = User.builder()
            .email("dup@example.com").passwordHash("hash").fullName("Existing")
            .emailVerified(true).status(UserStatus.ACTIVE)
            .nextCheckinDeadline(LocalDateTime.now().plusDays(7))
            .lastCheckinAt(LocalDateTime.now())
            .build();
        when(userRepository.findByEmail("dup@example.com")).thenReturn(Optional.of(existing));

        RegisterRequest req = new RegisterRequest();
        req.setEmail("dup@example.com");
        req.setFullName("Dupe");
        req.setPassword("SecurePassword1!");

        assertThatThrownBy(() -> authService.register(req))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("already registered");

        verify(emailNotificationService, never()).sendVerificationEmail(any(), any());
    }

    @Test
    @DisplayName("register: unverified email re-registration overwrites and resends code")
    void registerUnverifiedEmailOverwritesAndResends() {
        UUID existingId = UUID.randomUUID();
        User unverified = User.builder()
            .email("unverified@example.com").passwordHash("oldhash").fullName("Old Name")
            .emailVerified(false).status(UserStatus.ACTIVE)
            .nextCheckinDeadline(LocalDateTime.now().plusDays(7))
            .lastCheckinAt(LocalDateTime.now())
            .emailVerificationToken("old-code")
            .build();
        when(userRepository.findByEmail("unverified@example.com")).thenReturn(Optional.of(unverified));
        when(userRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        RegisterRequest req = new RegisterRequest();
        req.setEmail("unverified@example.com");
        req.setFullName("New Name");
        req.setPassword("NewSecurePass1!");

        AuthResponse response = authService.register(req);
        assertThat(response.getAccessToken()).isNull();
        verify(emailNotificationService).sendVerificationEmail(any(), anyString());
    }

    // ==================== verifyEmail ====================

    @Test
    @DisplayName("verifyEmail: valid code marks user verified and returns tokens")
    void verifyEmailWithValidCodeReturnsTokens() {
        UUID userId = UUID.randomUUID();
        User user = User.builder()
            .email("verify@example.com").passwordHash("hash").fullName("Verifier")
            .emailVerified(false).status(UserStatus.ACTIVE)
            .emailVerificationToken("123456")
            .emailVerificationTokenExpiry(LocalDateTime.now().plusMinutes(10))
            .nextCheckinDeadline(LocalDateTime.now().plusDays(7))
            .lastCheckinAt(LocalDateTime.now())
            .build();
        when(userRepository.findByEmail("verify@example.com")).thenReturn(Optional.of(user));
        when(userRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var mockDetails = org.springframework.security.core.userdetails.User
            .withUsername("verify@example.com").password("n/a")
            .authorities(java.util.Collections.emptyList()).build();
        when(userDetailsService.loadUserByUsername("verify@example.com")).thenReturn(mockDetails);
        when(jwtUtil.generateToken(any(), any())).thenReturn("access-token");
        when(jwtUtil.generateRefreshToken(any())).thenReturn("refresh-token");

        AuthResponse response = authService.verifyEmail("verify@example.com", "123456");

        assertThat(response.getAccessToken()).isEqualTo("access-token");
        assertThat(response.getRefreshToken()).isEqualTo("refresh-token");
        assertThat(user.getEmailVerified()).isTrue();
        assertThat(user.getEmailVerificationToken()).isNull();
    }

    @Test
    @DisplayName("verifyEmail: wrong code throws IllegalArgumentException")
    void verifyEmailWithWrongCodeThrows() {
        User user = User.builder()
            .email("test@example.com").passwordHash("hash").fullName("Test")
            .emailVerified(false).status(UserStatus.ACTIVE)
            .emailVerificationToken("654321")
            .emailVerificationTokenExpiry(LocalDateTime.now().plusMinutes(10))
            .nextCheckinDeadline(LocalDateTime.now().plusDays(7))
            .lastCheckinAt(LocalDateTime.now())
            .build();
        when(userRepository.findByEmail("test@example.com")).thenReturn(Optional.of(user));

        assertThatThrownBy(() -> authService.verifyEmail("test@example.com", "000000"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Invalid verification code");
    }

    @Test
    @DisplayName("verifyEmail: expired code throws IllegalArgumentException")
    void verifyEmailWithExpiredCodeThrows() {
        User user = User.builder()
            .email("expired@example.com").passwordHash("hash").fullName("Expired")
            .emailVerified(false).status(UserStatus.ACTIVE)
            .emailVerificationToken("123456")
            .emailVerificationTokenExpiry(LocalDateTime.now().minusMinutes(1)) // EXPIRED
            .nextCheckinDeadline(LocalDateTime.now().plusDays(7))
            .lastCheckinAt(LocalDateTime.now())
            .build();
        when(userRepository.findByEmail("expired@example.com")).thenReturn(Optional.of(user));
        when(userRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        assertThatThrownBy(() -> authService.verifyEmail("expired@example.com", "123456"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("expired");
    }

    @Test
    @DisplayName("verifyEmail: already-verified email throws IllegalArgumentException")
    void verifyAlreadyVerifiedEmailThrows() {
        User user = User.builder()
            .email("done@example.com").passwordHash("hash").fullName("Done")
            .emailVerified(true).status(UserStatus.ACTIVE)
            .nextCheckinDeadline(LocalDateTime.now().plusDays(7))
            .lastCheckinAt(LocalDateTime.now())
            .build();
        when(userRepository.findByEmail("done@example.com")).thenReturn(Optional.of(user));

        assertThatThrownBy(() -> authService.verifyEmail("done@example.com", "123456"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("already verified");
    }

    // ==================== verificationCode format ====================

    @Test
    @DisplayName("register: verification code is always exactly 6 digits")
    void verificationCodeIs6Digits() {
        when(userRepository.findByEmail(any())).thenReturn(Optional.empty());
        // Capture what code is sent to the email service
        java.util.concurrent.atomic.AtomicReference<String> capturedCode = new java.util.concurrent.atomic.AtomicReference<>();
        doAnswer(inv -> { capturedCode.set(inv.getArgument(1)); return null; })
            .when(emailNotificationService).sendVerificationEmail(any(), anyString());
        when(userRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        RegisterRequest req = new RegisterRequest();
        req.setEmail("code@example.com");
        req.setFullName("Code Test");
        req.setPassword("SecurePass1!");

        authService.register(req);

        String code = capturedCode.get();
        assertThat(code).matches("\\d{6}");  // exactly 6 digits
    }
}
