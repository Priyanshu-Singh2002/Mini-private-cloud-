package com.minicloud.dto;

import java.time.LocalDateTime;

public record UserProfileResponse(
        Long id,
        String username,
        String email,
        String uniqueUserId,
        String fullName,
        String phoneNumber,
        String organization,
        String role,
        String status,
        LocalDateTime createdAt
) {
}
