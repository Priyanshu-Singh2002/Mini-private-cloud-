package com.minicloud.service;

import com.minicloud.dto.UpdateUserProfileRequest;
import com.minicloud.dto.UserProfileResponse;
import com.minicloud.entity.AppUser;
import com.minicloud.repository.AppUserRepository;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserProfileServiceTest {

    @Mock
    private AppUserRepository userRepository;

    @Mock
    private AuditLogService auditLogService;

    @InjectMocks
    private UserProfileService userProfileService;

    @Test
    void updatesUserDetailsWithoutChangingLoginIdentity() {
        AppUser user = new AppUser();
        ReflectionTestUtils.setField(user, "id", 7L);
        user.setUsername("alice");
        user.setEmail("alice@example.com");
        user.setFullName("Alice Example");
        user.setPhoneNumber("111");
        user.setOrganization("Old Org");
        when(userRepository.findById(7L)).thenReturn(Optional.of(user));

        UserProfileResponse response = userProfileService.updateProfile(
                7L,
                new UpdateUserProfileRequest(
                        "  Alice Example  ",
                        " 222 ",
                        " New Org "));

        assertEquals("Alice Example", response.fullName());
        assertEquals("222", response.phoneNumber());
        assertEquals("New Org", response.organization());
        assertEquals("alice", response.username());
        assertEquals("alice@example.com", response.email());
        verify(auditLogService).record(
                7L,
                "alice",
                null,
                "USER_PROFILE_UPDATED",
                "USER",
                7L,
                null,
                "User alice updated their profile details.");
    }

    @Test
    void rejectsBlankProfileDetails() {
        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> userProfileService.updateProfile(
                        7L,
                        new UpdateUserProfileRequest("", "222", "Org")));

        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
    }
}
