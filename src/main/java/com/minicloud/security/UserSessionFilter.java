package com.minicloud.security;

import com.minicloud.service.UserSessionService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

public class UserSessionFilter extends OncePerRequestFilter {

    private final UserSessionService sessionService;

    public UserSessionFilter(UserSessionService sessionService) {
        this.sessionService = sessionService;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri != null && (uri.endsWith("/api/auth/login")
                || uri.endsWith("/api/auth/register")
                || uri.endsWith("/api/auth/bootstrap-admin")
                || uri.endsWith("/api/auth/logout"));
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken jwtAuth) {
            Object userIdClaim = jwtAuth.getToken().getClaim("userId");
            Object sessionIdClaim = jwtAuth.getToken().getClaim("sessionId");
            if (!(userIdClaim instanceof Number userId)
                    || !(sessionIdClaim instanceof String sessionId)
                    || !sessionService.isValid(sessionId, userId.longValue())) {
                SecurityContextHolder.clearContext();
                reject(response);
                return;
            }
        }
        filterChain.doFilter(request, response);
    }

    private static void reject(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.getWriter().write(
                "{\"error\":\"Session expired or revoked. Please log in again.\"}");
    }
}
