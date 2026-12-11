package com.minicloud.dto;

public record UpdateUserProfileRequest(
        String fullName,
        String phoneNumber,
        String organization
) {
}
