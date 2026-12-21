package com.restaurant.pos.auth.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.restaurant.pos.auth.service.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DemoScopedTokenFilterTest {

    private final UserDetails demoUser = User.withUsername("demo1@cafeqr.in").password("x").roles("ADMIN").build();
    private JwtService jwtService;
    private JwtAuthenticationFilter filter;

    @BeforeEach
    void setUp() {
        jwtService = new JwtService();
        ReflectionTestUtils.setField(jwtService, "privateKeyStr", "");
        ReflectionTestUtils.setField(jwtService, "publicKeyStr", "");
        ReflectionTestUtils.setField(jwtService, "jwtExpiration", 60_000L);
        ReflectionTestUtils.setField(jwtService, "refreshExpiration", 60_000L);
        jwtService.init();
        UserDetailsService users = username -> demoUser;
        filter = new JwtAuthenticationFilter(jwtService, users, new ObjectMapper());
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private String token(boolean demoScoped) {
        Map<String, Object> claims = new HashMap<>();
        claims.put("clientId", UUID.randomUUID().toString());
        if (demoScoped) {
            claims.put(JwtService.SCOPE_CLAIM, JwtService.DEMO_SCOPE);
            claims.put(JwtService.DEMO_CLAIM, true);
        }
        return jwtService.generateToken(claims, demoUser, 60_000L);
    }

    private MockHttpServletResponse run(String method, String path, String token, MockFilterChain chain) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(method, path);
        req.setServletPath(path);
        req.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, chain);
        return res;
    }

    @Test
    void demoTokenAllowsBusinessWorkflowsAndConfigurations() throws Exception {
        String demo = token(true);
        String[][] allowed = {
                {"POST", "/api/v1/pos/sale/orders"},
                {"DELETE", "/api/v1/orders/123"},
                {"POST", "/api/v1/expenses"},
                {"PUT", "/api/v1/configurations"},
                {"GET", "/api/v1/tables/active"},
                {"GET", "/api/v1/users/me"},
                {"GET", "/api/v1/users/menus"},
                {"GET", "/api/v1/clients/me"},
                {"GET", "/api/v1/organizations"},
                {"GET", "/api/v1/subscription/status"},
                {"POST", "/api/v1/auth/logout"},
                {"POST", "/api/v1/auth/demo-session"},
        };
        for (String[] pair : allowed) {
            MockFilterChain chain = new MockFilterChain();
            MockHttpServletResponse res = run(pair[0], pair[1], demo, chain);
            assertThat(chain.getRequest()).as(pair[0] + " " + pair[1]).isNotNull();
            assertThat(res.getStatus()).isEqualTo(200);
        }
    }

    @Test
    void demoTokenBlocksTakeoverBillingBackupsEmailAndTraversal() throws Exception {
        String demo = token(true);
        String[][] blocked = {
                {"GET", "/api/v1/users"},
                {"PUT", "/api/v1/users/123"},
                {"POST", "/api/v1/roles"},
                {"PUT", "/api/v1/clients/123"},
                {"POST", "/api/v1/organizations"},
                {"PUT", "/api/v1/organizations/123"},
                {"POST", "/api/v1/subscription/activate"},
                {"GET", "/api/v1/backups"},
                {"POST", "/api/v1/backups/restore/confirm"},
                {"PUT", "/api/v1/backup-settings"},
                {"POST", "/api/v1/tables/123/send-qr"},
                {"POST", "/api/v1/auth/change-password"},
                {"POST", "/api/v1/auth/forgot-password"},
                {"POST", "/api/v1/auth/reset-password"},
                {"POST", "/api/v1/ai/token"},
                {"POST", "/api/v1/whatsapp/send"},
                {"GET", "/api/v1/founder/dashboard"},
                {"GET", "/api/v1/orders/../users"},
                {"GET", "/api/v1/orders/%2e%2e/users"},
        };
        for (String[] pair : blocked) {
            MockFilterChain chain = new MockFilterChain();
            MockHttpServletResponse res = run(pair[0], pair[1], demo, chain);
            assertThat(chain.getRequest()).as(pair[0] + " " + pair[1] + " must be blocked").isNull();
            assertThat(res.getStatus()).isEqualTo(403);
            assertThat(res.getContentAsString()).contains("live demo");
        }
    }

    @Test
    void normalLoginTokenRemainsUnrestricted() throws Exception {
        MockFilterChain chain = new MockFilterChain();
        run("PUT", "/api/v1/users/123", token(false), chain);
        assertThat(chain.getRequest()).isNotNull();
    }
}
