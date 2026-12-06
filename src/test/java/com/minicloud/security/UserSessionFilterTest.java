package com.minicloud.security;

import com.minicloud.service.UserSessionService;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UserSessionFilterTest {

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void rejectsExpiredOrRevokedSessionsBeforeControllerExecution() throws Exception {
        UserSessionService sessionService = mock(UserSessionService.class);
        when(sessionService.isValid("session-id", 42L)).thenReturn(false);
        UserSessionFilter filter = new UserSessionFilter(sessionService);
        setAuthentication();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/files");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = (req, res) -> fail("Request should not reach the controller.");

        filter.doFilter(request, response, chain);

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("Session expired or revoked"));
    }

    @Test
    void allowsRequestsForValidSessions() throws Exception {
        UserSessionService sessionService = mock(UserSessionService.class);
        when(sessionService.isValid("session-id", 42L)).thenReturn(true);
        UserSessionFilter filter = new UserSessionFilter(sessionService);
        setAuthentication();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/files");
        MockHttpServletResponse response = new MockHttpServletResponse();
        boolean[] chainReached = { false };
        FilterChain chain = (req, res) -> chainReached[0] = true;

        filter.doFilter(request, response, chain);

        assertTrue(chainReached[0]);
    }

    private static void setAuthentication() {
        Jwt jwt = Jwt.withTokenValue("test-token")
                .header("alg", "none")
                .claim("userId", 42L)
                .claim("sessionId", "session-id")
                .build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, java.util.List.of()));
    }
}
