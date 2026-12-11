package com.minicloud.service;

import com.minicloud.dto.UpdateUserProfileRequest;
import com.minicloud.dto.UserProfileResponse;
import com.minicloud.entity.AppUser;
import com.minicloud.repository.AppUserRepository;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class UserProfileService {

    private final AppUserRepository userRepository;
    private final AuditLogService auditLogService;

    public UserProfileService(
            AppUserRepository userRepository,
            AuditLogService auditLogService) {
        this.userRepository = userRepository;
        this.auditLogService = auditLogService;
    }

    @Transactional(readOnly = true)
    public UserProfileResponse getProfile(Long userId) {
        return toResponse(getUser(userId));
    }

    @Transactional
    public UserProfileResponse updateProfile(
            Long userId,
            UpdateUserProfileRequest request) {
        if (request == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Profile details are required.");
        }

        String fullName = normalize(request.fullName(), "Full name", 100);
        String phoneNumber = normalize(
                request.phoneNumber(),
                "Phone number",
                30);
        String organization = normalize(
                request.organization(),
                "Organization",
                100);

        AppUser user = getUser(userId);
        user.setFullName(fullName);
        user.setPhoneNumber(phoneNumber);
        user.setOrganization(organization);

        auditLogService.record(
                user.getId(),
                user.getUsername(),
                user.getUniqueUserId(),
                "USER_PROFILE_UPDATED",
                "USER",
                user.getId(),
                user.getUniqueUserId(),
                "User " + user.getUsername()
                        + " updated their profile details.");

        return toResponse(user);
    }

    private AppUser getUser(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "User not found."));
    }

    private static String normalize(
            String value,
            String fieldName,
            int maxLength) {
        if (value == null || value.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    fieldName + " is required.");
        }

        String normalized = value.trim();
        if (normalized.length() > maxLength) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    fieldName + " must be " + maxLength
                            + " characters or fewer.");
        }

        return normalized;
    }

    private static UserProfileResponse toResponse(AppUser user) {
        return new UserProfileResponse(
                user.getId(),
                user.getUsername(),
                user.getEmail(),
                user.getUniqueUserId(),
                user.getFullName(),
                user.getPhoneNumber(),
                user.getOrganization(),
                user.getRole(),
                user.getStatus(),
                user.getCreatedAt());
    }
}
