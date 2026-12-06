package com.minicloud.dto;

import java.time.Instant;

public record SessionActivityResponse(
        Instant expiresAt,
        Instant maxExpiresAt,
        long idleTimeoutSeconds) {
}
