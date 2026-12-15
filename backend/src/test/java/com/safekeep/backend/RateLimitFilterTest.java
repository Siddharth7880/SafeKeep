package com.safekeep.backend;

import com.safekeep.backend.config.RateLimitFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import jakarta.servlet.ServletException;
import java.io.IOException;
import static org.assertj.core.api.Assertions.*;

@DisplayName("RateLimitFilter tests")
class RateLimitFilterTest {
    private RateLimitFilter filter;
    @BeforeEach void setUp() { filter = new RateLimitFilter(); }

    private MockHttpServletResponse req(String method, String uri, String ip) throws ServletException, IOException {
        MockHttpServletRequest r = new MockHttpServletRequest(method, uri);
        r.setRemoteAddr(ip);
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(r, res, new MockFilterChain());
        return res;
    }

    @Test @DisplayName("Login: 10 allowed, 11th blocked")
    void loginLimit() throws Exception {
        for (int i=0;i<10;i++) assertThat(req("POST","/api/auth/login","1.1.1.1").getStatus()).isEqualTo(200);
        assertThat(req("POST","/api/auth/login","1.1.1.1").getStatus()).isEqualTo(429);
    }

    @Test @DisplayName("Register: 5 allowed, 6th blocked")
    void registerLimit() throws Exception {
        for (int i=0;i<5;i++) assertThat(req("POST","/api/auth/register","1.1.1.2").getStatus()).isEqualTo(200);
        assertThat(req("POST","/api/auth/register","1.1.1.2").getStatus()).isEqualTo(429);
    }

    @Test @DisplayName("Forgot-password: 3 allowed, 4th blocked")
    void forgotLimit() throws Exception {
        for (int i=0;i<3;i++) assertThat(req("POST","/api/auth/forgot-password","1.1.1.3").getStatus()).isEqualTo(200);
        assertThat(req("POST","/api/auth/forgot-password","1.1.1.3").getStatus()).isEqualTo(429);
    }

    @Test @DisplayName("Vault: 60 allowed, 61st blocked")
    void vaultLimit() throws Exception {
        for (int i=0;i<60;i++) assertThat(req("GET","/api/vault/items","1.1.1.4").getStatus()).isEqualTo(200);
        assertThat(req("GET","/api/vault/items","1.1.1.4").getStatus()).isEqualTo(429);
    }

    @Test @DisplayName("GET /api/auth/me not rate-limited")
    void nonLimitedPasses() throws Exception {
        for (int i=0;i<100;i++) assertThat(req("GET","/api/auth/me","1.1.1.5").getStatus()).isEqualTo(200);
    }

    @Test @DisplayName("Different IPs have independent buckets")
    void ipIsolation() throws Exception {
        for (int i=0;i<5;i++) req("POST","/api/auth/register","10.0.0.1");
        assertThat(req("POST","/api/auth/register","10.0.0.1").getStatus()).isEqualTo(429);
        assertThat(req("POST","/api/auth/register","10.0.0.2").getStatus()).isEqualTo(200);
    }

    @Test @DisplayName("429 response is JSON with status 429")
    void blockedResponseIsJson() throws Exception {
        for (int i=0;i<5;i++) req("POST","/api/auth/register","9.9.9.9");
        MockHttpServletResponse blocked = req("POST","/api/auth/register","9.9.9.9");
        assertThat(blocked.getStatus()).isEqualTo(429);
        assertThat(blocked.getContentType()).contains("application/json");
        assertThat(blocked.getContentAsString()).contains("\"status\":429");
    }
}