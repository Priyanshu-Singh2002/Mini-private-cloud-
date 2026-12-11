package com.minicloud.service;

import com.minicloud.dto.StorageUsageResponse;
import com.minicloud.dto.UpdateStorageQuotaRequest;
import com.minicloud.dto.UserStorageStats;
import com.minicloud.entity.AppUser;
import com.minicloud.repository.AppUserRepository;
import com.minicloud.repository.StoredFileRepository;
import com.minicloud.storage.StorageQuotaPolicy;

import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

@Service
public class StorageQuotaService {

    private static final Logger logger =
            LoggerFactory.getLogger(StorageQuotaService.class);

    private final AppUserRepository userRepository;
    private final StoredFileRepository storedFileRepository;
    private final AuditLogService auditLogService;
    private final EmailService emailService;
    private final ConcurrentHashMap<Long, Object> uploadLocks = new ConcurrentHashMap<>();

    public StorageQuotaService(
            AppUserRepository userRepository,
            StoredFileRepository storedFileRepository,
            AuditLogService auditLogService,
            EmailService emailService) {

        this.userRepository = userRepository;
        this.storedFileRepository = storedFileRepository;
        this.auditLogService = auditLogService;
        this.emailService = emailService;
    }

    public Object lockForUser(Long userId) {
        return uploadLocks.computeIfAbsent(userId, id -> new Object());
    }

    @Transactional
    public void lockUserForFileMutation(Long userId) {
        userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED,
                        "Authenticated user was not found."));
    }

    @Transactional
    public void enforceQuotaForUpload(Long userId, long incomingFileSizeBytes) {
        AppUser user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED,
                        "Authenticated user was not found."));

        long quotaBytes = resolveQuota(user);
        long usedBytes = currentUsageBytes(userId);

        if (incomingFileSizeBytes > Long.MAX_VALUE - usedBytes
                || usedBytes + incomingFileSizeBytes > quotaBytes) {
            throw new ResponseStatusException(
                    HttpStatus.CONTENT_TOO_LARGE,
                    "Upload exceeds your storage quota. "
                            + "Used "
                            + usedBytes
                            + " of "
                            + quotaBytes
                            + " bytes.");
        }
    }

    @Transactional
    public void enforceQuotaForReplacement(
            Long userId,
            long existingFileSizeBytes,
            long replacementFileSizeBytes) {
        AppUser user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED,
                        "Authenticated user was not found."));

        long quotaBytes = resolveQuota(user);
        long usedBytes = currentUsageBytes(userId);
        long usageWithoutCurrentFile = Math.max(
                0L,
                usedBytes - existingFileSizeBytes);

        if (replacementFileSizeBytes
                        > Long.MAX_VALUE - usageWithoutCurrentFile
                || usageWithoutCurrentFile + replacementFileSizeBytes
                        > quotaBytes) {
            throw new ResponseStatusException(
                    HttpStatus.CONTENT_TOO_LARGE,
                    "The saved file would exceed your storage quota.");
        }
    }

    @Transactional(readOnly = true)
    public StorageUsageResponse getUsage(Long userId) {
        AppUser user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "User not found."));

        return toUsageResponse(user);
    }

    @Transactional
    public UserStorageStats updateQuota(
            Long userId,
            UpdateStorageQuotaRequest request,
            Long adminId) {

        if (request == null || request.storageQuotaBytes() == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "storageQuotaBytes is required.");
        }

        long quotaBytes = request.storageQuotaBytes();

        if (quotaBytes < StorageQuotaPolicy.MIN_QUOTA_BYTES) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Storage quota must be a positive number of bytes.");
        }

        if (quotaBytes > StorageQuotaPolicy.MAX_QUOTA_BYTES) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Storage quota exceeds the maximum of 1 TiB.");
        }

        AppUser user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "User not found."));

        AppUser admin = userRepository.findById(adminId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED,
                        "Authenticated administrator was not found."));

        long oldQuota = resolveQuota(user);

        user.setStorageQuotaBytes(quotaBytes);

        auditLogService.record(
                admin.getId(),
                admin.getUsername(),
                admin.getUniqueUserId(),
                "USER_QUOTA_UPDATED",
                "USER",
                user.getId(),
                user.getUniqueUserId(),
                "Storage quota for user " + user.getUsername()
                        + " changed from " + oldQuota
                        + " bytes to " + quotaBytes + " bytes.");

        if (quotaBytes > oldQuota) {
            String recipientEmail = user.getEmail();
            String recipientName = user.getFullName();
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(
                        new TransactionSynchronization() {

                            @Override
                            public void afterCommit() {
                                sendQuotaIncreaseEmail(
                                        recipientEmail,
                                        recipientName,
                                        oldQuota,
                                        quotaBytes);
                            }
                        });
            } else {
                sendQuotaIncreaseEmail(
                        recipientEmail,
                        recipientName,
                        oldQuota,
                        quotaBytes);
            }
        }

        return toUserStorageStats(user);
    }

    private void sendQuotaIncreaseEmail(
            String recipientEmail,
            String recipientName,
            long oldQuota,
            long newQuota) {
        String displayName = recipientName == null || recipientName.isBlank()
                ? "User"
                : recipientName;
        String subject = "Your Mini Private Cloud storage quota increased";
        String body = """
                Hello %s,

                Your Mini Private Cloud storage quota has been increased.

                Previous quota: %s
                New quota: %s

                You can view your current storage usage in your workspace.

                Regards,
                Mini Private Cloud Administration Team
                """.formatted(
                displayName,
                formatQuota(oldQuota),
                formatQuota(newQuota));

        try {
            emailService.sendEmail(recipientEmail, subject, body);
        } catch (Exception exception) {
            logger.error(
                    "Quota was increased, but notification email "
                            + "could not be sent to {}",
                    recipientEmail,
                    exception);
        }
    }

    private static String formatQuota(long bytes) {
        String[] units = {"B", "KB", "MB", "GB", "TB"};
        double value = bytes;
        int unitIndex = 0;

        while (value >= 1024 && unitIndex < units.length - 1) {
            value /= 1024;
            unitIndex++;
        }

        return "%.2f %s".formatted(value, units[unitIndex]);
    }

    public UserStorageStats toUserStorageStats(AppUser user) {
        long usedBytes = currentUsageBytes(user.getId());
        long fileCount = storedFileRepository.countByUserId(user.getId());
        long quotaBytes = resolveQuota(user);
        long remainingBytes = Math.max(0L, quotaBytes - usedBytes);

        return new UserStorageStats(
                user.getId(),
                user.getUsername(),
                user.getEmail(),
                user.getRole(),
                user.getStatus(),
                fileCount,
                usedBytes,
                quotaBytes,
                remainingBytes,
                usagePercent(usedBytes, quotaBytes));
    }

    private StorageUsageResponse toUsageResponse(AppUser user) {
        long usedBytes = currentUsageBytes(user.getId());
        long fileCount = storedFileRepository.countByUserId(user.getId());
        long quotaBytes = resolveQuota(user);
        long remainingBytes = Math.max(0L, quotaBytes - usedBytes);

        return new StorageUsageResponse(
                user.getId(),
                fileCount,
                usedBytes,
                quotaBytes,
                remainingBytes,
                usagePercent(usedBytes, quotaBytes));
    }

    private long currentUsageBytes(Long userId) {
        Long usedBytes = storedFileRepository.calculateStorageBytesByUserId(userId);
        return usedBytes == null ? 0L : usedBytes;
    }

    private static long resolveQuota(AppUser user) {
        Long quota = user.getStorageQuotaBytes();
        return quota == null
                ? StorageQuotaPolicy.DEFAULT_QUOTA_BYTES
                : quota;
    }

    static double usagePercent(long usedBytes, long quotaBytes) {
        if (quotaBytes <= 0L) {
            return 100.0;
        }

        double percent = (usedBytes * 100.0) / quotaBytes;
        return Math.round(Math.min(percent, 100.0) * 10.0) / 10.0;
    }
}
