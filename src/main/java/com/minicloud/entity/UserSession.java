package com.minicloud.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(
        name = "user_sessions",
        indexes = @Index(name = "idx_user_sessions_user_id", columnList = "user_id"))
public class UserSession {

    @Id
    @Column(length = 36, nullable = false)
    private String id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "login_at", nullable = false)
    private Instant loginAt;

    @Column(name = "last_activity_at", nullable = false)
    private Instant lastActivityAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "max_expires_at", nullable = false)
    private Instant maxExpiresAt;

    @Column(nullable = false, length = 20)
    private String status;

    protected UserSession() {
    }

    public UserSession(
            String id,
            Long userId,
            Instant loginAt,
            Instant lastActivityAt,
            Instant expiresAt,
            Instant maxExpiresAt,
            String status) {
        this.id = id;
        this.userId = userId;
        this.loginAt = loginAt;
        this.lastActivityAt = lastActivityAt;
        this.expiresAt = expiresAt;
        this.maxExpiresAt = maxExpiresAt;
        this.status = status;
    }

    public String getId() {
        return id;
    }

    public Long getUserId() {
        return userId;
    }

    public Instant getLoginAt() {
        return loginAt;
    }

    public Instant getLastActivityAt() {
        return lastActivityAt;
    }

    public void setLastActivityAt(Instant lastActivityAt) {
        this.lastActivityAt = lastActivityAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Instant expiresAt) {
        this.expiresAt = expiresAt;
    }

    public Instant getMaxExpiresAt() {
        return maxExpiresAt;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }
}
