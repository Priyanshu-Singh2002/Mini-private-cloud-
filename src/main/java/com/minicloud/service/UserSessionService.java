package com.minicloud.service;

import com.minicloud.entity.UserSession;
import com.minicloud.repository.UserSessionRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class UserSessionService {

    private static final String ACTIVE = "ACTIVE";
    private static final String EXPIRED = "EXPIRED";
    private static final String REVOKED = "REVOKED";
    private static final Duration ACTIVITY_WRITE_INTERVAL = Duration.ofSeconds(5);

    private final UserSessionRepository sessionRepository;
    private final Duration idleTimeout;
    private final Duration maxLifetime;

    public UserSessionService(
            UserSessionRepository sessionRepository,
            @Value("${app.session.idle-timeout-minutes:15}") long idleTimeoutMinutes,
            @Value("${app.session.max-lifetime-hours:8}") long maxLifetimeHours) {
        if (idleTimeoutMinutes <= 0 || maxLifetimeHours <= 0) {
            throw new IllegalArgumentException("Session timeouts must be positive.");
        }
        this.sessionRepository = sessionRepository;
        this.idleTimeout = Duration.ofMinutes(idleTimeoutMinutes);
        this.maxLifetime = Duration.ofHours(maxLifetimeHours);
    }

    @Transactional
    public UserSession create(Long userId) {
        Instant now = Instant.now();
        Instant maxExpiresAt = now.plus(maxLifetime);
        Instant expiresAt = min(now.plus(idleTimeout), maxExpiresAt);
        UserSession session = new UserSession(
                UUID.randomUUID().toString(),
                userId,
                now,
                now,
                expiresAt,
                maxExpiresAt,
                ACTIVE);
        return sessionRepository.save(session);
    }

    @Transactional
    public boolean isValid(String sessionId, Long userId) {
        UserSession session = sessionRepository.findByIdAndUserId(sessionId, userId)
                .orElse(null);
        if (session == null || !ACTIVE.equals(session.getStatus())) {
            return false;
        }

        Instant now = Instant.now();
        if (!now.isBefore(session.getExpiresAt())
                || !now.isBefore(session.getMaxExpiresAt())) {
            session.setStatus(EXPIRED);
            return false;
        }
        return true;
    }

    @Transactional
    public UserSession recordActivity(String sessionId, Long userId) {
        UserSession session = sessionRepository.findByIdAndUserId(sessionId, userId)
                .orElseThrow(UserSessionService::expiredSession);
        Instant now = Instant.now();

        if (!ACTIVE.equals(session.getStatus())
                || !now.isBefore(session.getExpiresAt())
                || !now.isBefore(session.getMaxExpiresAt())) {
            if (ACTIVE.equals(session.getStatus())) {
                session.setStatus(EXPIRED);
            }
            throw expiredSession();
        }

        if (!now.isBefore(session.getLastActivityAt().plus(ACTIVITY_WRITE_INTERVAL))) {
            session.setLastActivityAt(now);
            session.setExpiresAt(min(now.plus(idleTimeout), session.getMaxExpiresAt()));
            sessionRepository.save(session);
        }
        return session;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void revoke(String sessionId, Long userId) {
        if (sessionId == null || userId == null) {
            return;
        }
        sessionRepository.findByIdAndUserId(sessionId, userId).ifPresent(session -> {
            if (ACTIVE.equals(session.getStatus())) {
                session.setStatus(REVOKED);
                sessionRepository.save(session);
            }
        });
    }

    public long getIdleTimeoutSeconds() {
        return idleTimeout.toSeconds();
    }

    private static ResponseStatusException expiredSession() {
        return new ResponseStatusException(
                HttpStatus.UNAUTHORIZED,
                "Session expired or revoked. Please log in again.");
    }

    private static Instant min(Instant first, Instant second) {
        return first.isBefore(second) ? first : second;
    }
}
