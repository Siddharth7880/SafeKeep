package com.safekeep.backend;

import com.safekeep.backend.security.JwtUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

@DisplayName("JwtUtil tests")
class JwtUtilTest {

    private JwtUtil jwtUtil;
    private static final String TEST_SECRET = "dGVzdC1zZWNyZXQta2V5LXRoYXQtaXMtbG9uZy1lbm91Z2gtZm9yLUhTNTEyLXRlc3Rpbmct";

    @BeforeEach
    void setUp() {
        jwtUtil = new JwtUtil();
        ReflectionTestUtils.setField(jwtUtil, "jwtSecret", TEST_SECRET);
        ReflectionTestUtils.setField(jwtUtil, "jwtExpirationMs", 86_400_000L);
        ReflectionTestUtils.setField(jwtUtil, "refreshExpirationMs", 604_800_000L);
    }

    private UserDetails ud(String email) {
        return User.withUsername(email).password("n/a").authorities(Collections.emptyList()).build();
    }

    @Test @DisplayName("generateToken: subject equals email")
    void tokenSubjectIsEmail() {
        String email = "alice@example.com";
        String token = jwtUtil.generateToken(ud(email), UUID.randomUUID());
        assertThat(jwtUtil.extractUsername(token)).isEqualTo(email);
    }

    @Test @DisplayName("generateToken: userId claim embedded and extractable")
    void tokenEmbedsUserId() {
        UUID userId = UUID.randomUUID();
        String token = jwtUtil.generateToken(ud("alice@example.com"), userId);
        assertThat(jwtUtil.extractUserId(token)).isEqualTo(userId);
    }

    @Test @DisplayName("generateRefreshToken: no userId claim (null)")
    void refreshTokenHasNoUserId() {
        String refresh = jwtUtil.generateRefreshToken(ud("alice@example.com"));
        assertThat(jwtUtil.extractUserId(refresh)).isNull();
    }

    @Test @DisplayName("isTokenValid: true for fresh, matching token")
    void validTokenPassesValidation() {
        UserDetails user = ud("bob@example.com");
        String token = jwtUtil.generateToken(user, UUID.randomUUID());
        assertThat(jwtUtil.isTokenValid(token, user)).isTrue();
    }

    @Test @DisplayName("isTokenValid: false for wrong user")
    void wrongUserFailsValidation() {
        String token = jwtUtil.generateToken(ud("alice@example.com"), UUID.randomUUID());
        assertThat(jwtUtil.isTokenValid(token, ud("bob@example.com"))).isFalse();
    }

    @Test @DisplayName("isTokenValid: false for tampered signature")
    void tamperedTokenFailsValidation() {
        UserDetails user = ud("charlie@example.com");
        String token = jwtUtil.generateToken(user, UUID.randomUUID());
        String tampered = token.substring(0, token.length() - 1) + "X";
        assertThat(jwtUtil.isTokenValid(tampered, user)).isFalse();
    }

    @Test @DisplayName("isTokenValid: false for expired token")
    void expiredTokenFailsValidation() throws InterruptedException {
        ReflectionTestUtils.setField(jwtUtil, "jwtExpirationMs", 1L);
        UserDetails user = ud("dave@example.com");
        String token = jwtUtil.generateToken(user, UUID.randomUUID());
        Thread.sleep(10);
        assertThat(jwtUtil.isTokenValid(token, user)).isFalse();
    }

    @Test @DisplayName("isTokenValid: false for garbage input")
    void garbageTokenFailsValidation() {
        assertThat(jwtUtil.isTokenValid("not.a.token", ud("eve@example.com"))).isFalse();
    }

    @Test @DisplayName("Two users get different tokens")
    void differentUsersGetDifferentTokens() {
        String tokenA = jwtUtil.generateToken(ud("a@x.com"), UUID.randomUUID());
        String tokenB = jwtUtil.generateToken(ud("b@x.com"), UUID.randomUUID());
        assertThat(tokenA).isNotEqualTo(tokenB);
    }
}
