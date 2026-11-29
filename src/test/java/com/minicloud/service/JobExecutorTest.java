
package com.minicloud.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.minicloud.entity.AppUser;
import com.minicloud.entity.ComputeJob;
import com.minicloud.entity.StoredFile;
import com.minicloud.job.JobPriority;
import com.minicloud.job.JobStatus;
import com.minicloud.job.JobType;
import com.minicloud.repository.AppUserRepository;
import com.minicloud.repository.ComputeJobRepository;
import com.minicloud.repository.StoredFileRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class JobExecutorTest {

    @Mock
    private ComputeJobRepository jobRepository;

    @Mock
    private AppUserRepository userRepository;

    @Mock
    private StoredFileRepository storedFileRepository;

    @Mock
    private FileStorageService fileStorageService;

    @Mock
    private AuditLogService auditLogService;

    private JobExecutor jobExecutor;
    private AppUser owner;

    @BeforeEach
    void setUp() {
        jobExecutor = new JobExecutor(
                jobRepository,
                userRepository,
                storedFileRepository,
                fileStorageService,
                new ObjectMapper(),
                auditLogService,
                1024);

        owner = new AppUser();
        ReflectionTestUtils.setField(owner, "id", 4L);
        owner.setUsername("alice");
        owner.setUniqueUserId("MC-12345678");
    }

    @Test
    void batchSumCompletesWithResult() {
        ComputeJob job = runningJob(
                JobType.BATCH_SUM,
                "{\"values\":[2,3,5]}");

        when(jobRepository.findById(8L))
                .thenReturn(Optional.of(job));

        when(userRepository.findById(4L))
                .thenReturn(Optional.of(owner));

        jobExecutor.execute(8L);

        assertEquals(JobStatus.COMPLETED, job.getStatus());
        assertNotNull(job.getCompletedAt());
        assertTrue(job.getResult().contains("\"sum\":10"));
        assertNull(job.getErrorMessage());

        verify(auditLogService).record(
                eq(4L),
                eq("alice"),
                eq("MC-12345678"),
                eq("JOB_COMPLETED"),
                eq("JOB"),
                eq(8L),
                isNull(),
                anyString(),
                eq(AuditLogService.SUCCESS));
    }

    @Test
    void textStatsUsesOwnedFileContents() {
        ComputeJob job = runningJob(
                JobType.TEXT_STATS,
                "{\"fileId\":15}");

        StoredFile storedFile = new StoredFile();
        storedFile.setUserId(4L);
        storedFile.setStoredFilename(
                "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        storedFile.setOriginalFilename("notes.txt");
        storedFile.setFileSize(12L);

        when(jobRepository.findById(8L))
                .thenReturn(Optional.of(job));

        when(userRepository.findById(4L))
                .thenReturn(Optional.of(owner));

        when(storedFileRepository.findByIdAndUserId(15L, 4L))
                .thenReturn(Optional.of(storedFile));

        when(fileStorageService.readBoundedText(
                storedFile.getStoredFilename(), 1024L))
                .thenReturn("hello world\nsecond");

        jobExecutor.execute(8L);

        assertEquals(JobStatus.COMPLETED, job.getStatus());
        assertTrue(job.getResult().contains("\"wordCount\":3"));
        assertTrue(job.getResult().contains("\"lineCount\":2"));

        verify(auditLogService).record(
                eq(4L),
                eq("alice"),
                eq("MC-12345678"),
                eq("JOB_COMPLETED"),
                eq("JOB"),
                eq(8L),
                isNull(),
                anyString(),
                eq(AuditLogService.SUCCESS));
    }

    @Test
    void missingFileFailsTheJob() {
        ComputeJob job = runningJob(
                JobType.CSV_STATS,
                "{\"fileId\":99}");

        when(jobRepository.findById(8L))
                .thenReturn(Optional.of(job));

        when(userRepository.findById(4L))
                .thenReturn(Optional.of(owner));

        when(storedFileRepository.findByIdAndUserId(99L, 4L))
                .thenReturn(Optional.empty());

        jobExecutor.execute(8L);

        assertEquals(JobStatus.FAILED, job.getStatus());

        assertEquals(
                "The job input file was not found.",
                job.getErrorMessage());

        assertNotNull(job.getCompletedAt());

        verify(auditLogService).record(
                eq(4L),
                eq("alice"),
                eq("MC-12345678"),
                eq("JOB_FAILED"),
                eq("JOB"),
                eq(8L),
                isNull(),
                anyString(),
                eq(AuditLogService.FAILURE));
    }

    @Test
    void queuedJobsAreNotExecuted() {
        ComputeJob job = runningJob(
                JobType.BATCH_SUM,
                "{\"values\":[1]}");

        job.setStatus(JobStatus.QUEUED);

        when(jobRepository.findById(8L))
                .thenReturn(Optional.of(job));

        jobExecutor.execute(8L);

        assertEquals(JobStatus.QUEUED, job.getStatus());
        assertNull(job.getResult());

        verifyNoInteractions(auditLogService);
        verifyNoInteractions(userRepository);
    }

    private static ComputeJob runningJob(
            JobType type,
            String parameters) {

        ComputeJob job = new ComputeJob();

        job.setId(8L);
        job.setOwnerUserId(4L);
        job.setJobType(type);
        job.setPriority(JobPriority.MEDIUM);
        job.setStatus(JobStatus.RUNNING);
        job.setParameters(parameters);
        job.setSubmittedAt(LocalDateTime.now());
        job.setStartedAt(LocalDateTime.now());

        return job;
    }
}
