
package com.minicloud.dto;

import java.time.Instant;

public record LoginResponse(
        Long id,
        String username,
        String email,
        String role,
        String token,
        Instant expiresAt,
        Instant maxExpiresAt,
        long idleTimeoutSeconds
) {
}
