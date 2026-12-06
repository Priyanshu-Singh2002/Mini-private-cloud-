package com.minicloud.service;

import com.minicloud.entity.UserSession;
import com.minicloud.repository.UserSessionRepository;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserSessionServiceTest {

    @Mock
    private UserSessionRepository sessionRepository;

    private UserSessionService sessionService;

    @BeforeEach
    void setUp() {
        sessionService = new UserSessionService(sessionRepository, 15, 8);
    }

    @Test
    void createsIndependentSessionsForEachLogin() {
        when(sessionRepository.save(any(UserSession.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        UserSession first = sessionService.create(42L);
        UserSession second = sessionService.create(42L);

        assertNotEquals(first.getId(), second.getId());
        assertEquals(42L, first.getUserId());
        assertEquals("ACTIVE", first.getStatus());
        assertTrue(first.getExpiresAt().isBefore(first.getMaxExpiresAt()));
    }

    @Test
    void activityMovesIdleExpiryButNeverPastMaximumLifetime() {
        Instant now = Instant.now();
        Instant maxExpiresAt = now.plusSeconds(20);
        UserSession session = new UserSession(
                "session-id",
                42L,
                now.minusSeconds(600),
                now.minusSeconds(60),
                now.plusSeconds(840),
                maxExpiresAt,
                "ACTIVE");
        when(sessionRepository.findByIdAndUserId("session-id", 42L))
                .thenReturn(Optional.of(session));
        when(sessionRepository.save(any(UserSession.class))).thenAnswer(
                invocation -> invocation.getArgument(0));

        UserSession updated = sessionService.recordActivity("session-id", 42L);

        assertTrue(updated.getLastActivityAt().isAfter(now.minusSeconds(5)));
        assertEquals(maxExpiresAt, updated.getExpiresAt());
        verify(sessionRepository).save(session);
    }

    @Test
    void rejectsExpiredSessionEvenWhenStatusIsActive() {
        Instant now = Instant.now();
        UserSession session = new UserSession(
                "session-id",
                42L,
                now.minusSeconds(1800),
                now.minusSeconds(901),
                now.minusSeconds(1),
                now.plusSeconds(20000),
                "ACTIVE");
        when(sessionRepository.findByIdAndUserId("session-id", 42L))
                .thenReturn(Optional.of(session));

        assertFalse(sessionService.isValid("session-id", 42L));
        assertEquals("EXPIRED", session.getStatus());
    }

    @Test
    void rejectsRevokedSession() {
        Instant now = Instant.now();
        UserSession session = new UserSession(
                "session-id",
                42L,
                now,
                now,
                now.plusSeconds(900),
                now.plusSeconds(28800),
                "REVOKED");
        when(sessionRepository.findByIdAndUserId("session-id", 42L))
                .thenReturn(Optional.of(session));

        assertFalse(sessionService.isValid("session-id", 42L));
    }

    @Test
    void cannotRecordActivityForAnotherUsersSession() {
        when(sessionRepository.findByIdAndUserId("session-id", 7L))
                .thenReturn(Optional.empty());

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> sessionService.recordActivity("session-id", 7L));

        assertEquals(HttpStatus.UNAUTHORIZED, exception.getStatusCode());
    }

    @Test
    void revokesOnlyTheMatchingUsersSession() {
        Instant now = Instant.now();
        UserSession session = new UserSession(
                "session-id",
                42L,
                now,
                now,
                now.plusSeconds(900),
                now.plusSeconds(28800),
                "ACTIVE");
        when(sessionRepository.findByIdAndUserId("session-id", 42L))
                .thenReturn(Optional.of(session));
        when(sessionRepository.save(any(UserSession.class))).thenReturn(session);

        sessionService.revoke("session-id", 42L);

        assertEquals("REVOKED", session.getStatus());
        verify(sessionRepository).save(session);
        verify(sessionRepository, never()).findByIdAndUserId("session-id", 7L);
    }
}
