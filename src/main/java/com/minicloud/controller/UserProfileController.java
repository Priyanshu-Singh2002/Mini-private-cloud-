package com.minicloud.controller;

import com.minicloud.dto.UpdateUserProfileRequest;
import com.minicloud.dto.UserProfileResponse;
import com.minicloud.service.UserProfileService;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/users/me")
public class UserProfileController {

    private final UserProfileService userProfileService;

    public UserProfileController(UserProfileService userProfileService) {
        this.userProfileService = userProfileService;
    }

    @GetMapping
    public UserProfileResponse getMyProfile(
            @AuthenticationPrincipal Jwt jwt) {
        return userProfileService.getProfile(userId(jwt));
    }

    @PatchMapping
    public UserProfileResponse updateMyProfile(
            @RequestBody UpdateUserProfileRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        return userProfileService.updateProfile(userId(jwt), request);
    }

    private Long userId(Jwt jwt) {
        if (jwt == null) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Authentication is required.");
        }

        Object claim = jwt.getClaim("userId");
        if (!(claim instanceof Number number)) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Invalid user identity in token.");
        }

        return number.longValue();
    }
}
