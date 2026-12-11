package com.minicloud.service;

import com.minicloud.dto.RejectRegistrationRequest;
import com.minicloud.entity.AppUser;
import com.minicloud.repository.AppUserRepository;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminUserServiceTest {

    @Mock
    private AppUserRepository userRepository;

    @Mock
    private EmailService emailService;

    @Mock
    private AuditLogService auditLogService;

    @InjectMocks
    private AdminUserService adminUserService;

    @AfterEach
    void clearTransactionSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void rejectionSendsEmailWithAdministratorReasonAfterCommit() {
        AppUser applicant = new AppUser();
        ReflectionTestUtils.setField(applicant, "id", 7L);
        applicant.setUsername("alice");
        applicant.setEmail("alice@example.com");
        applicant.setFullName("Alice Example");
        applicant.setStatus("PENDING");

        AppUser admin = new AppUser();
        ReflectionTestUtils.setField(admin, "id", 1L);
        admin.setUsername("admin");

        when(userRepository.findByIdForUpdate(7L))
                .thenReturn(Optional.of(applicant));
        when(userRepository.findById(1L)).thenReturn(Optional.of(admin));

        TransactionSynchronizationManager.initSynchronization();
        adminUserService.rejectRegistration(
                7L,
                1L,
                new RejectRegistrationRequest("Incomplete application"));

        verify(emailService, org.mockito.Mockito.never())
                .sendEmail(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString());
        List<TransactionSynchronization> synchronizations =
                TransactionSynchronizationManager.getSynchronizations();
        synchronizations.forEach(TransactionSynchronization::afterCommit);

        assertEquals("REJECTED", applicant.getStatus());
        verify(emailService).sendEmail(
                eq("alice@example.com"),
                contains("registration"),
                contains("Incomplete application"));
    }
}
