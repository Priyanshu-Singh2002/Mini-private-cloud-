
package com.minicloud.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.minicloud.dto.JobResponse;
import com.minicloud.dto.SubmitJobRequest;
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
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class JobServiceTest {

    @Mock
    private ComputeJobRepository jobRepository;

    @Mock
    private AppUserRepository userRepository;

    @Mock
    private StoredFileRepository storedFileRepository;

    @Mock
    private AuditLogService auditLogService;

    private JobService jobService;
    private AppUser owner;

    @BeforeEach
    void setUp() {
        jobService = new JobService(
                jobRepository,
                userRepository,
                storedFileRepository,
                new ObjectMapper(),
                auditLogService,
                2,
                2,
                1024,
                5,
                10 * 1024,
                50 * 1024,
                4);

        owner = new AppUser();
        ReflectionTestUtils.setField(owner, "id", 4L);
        owner.setUsername("alice");
        owner.setUniqueUserId("MC-12345678");
    }

    @Test
    void submitCreatesQueuedJobWithoutExecutingIt() {
        when(jobRepository.countByStatus(JobStatus.QUEUED))
                .thenReturn(0L);

        when(jobRepository.countByOwnerUserIdAndStatusIn(eq(4L), any()))
                .thenReturn(0L);

        when(jobRepository.save(any(ComputeJob.class)))
                .thenAnswer(invocation -> {
                    ComputeJob job = invocation.getArgument(0);
                    job.setId(11L);
                    return job;
                });

        when(userRepository.findById(4L))
                .thenReturn(Optional.of(owner));

        JobResponse response = jobService.submit(
                4L,
                new SubmitJobRequest(
                        "BATCH_SUM",
                        "HIGH",
                        null,
                        List.of(1.0, 2.5)));

        assertEquals(11L, response.id());
        assertEquals(JobStatus.QUEUED, response.status());
        assertEquals(JobPriority.HIGH, response.priority());

        verify(jobRepository).save(any(ComputeJob.class));

        verify(auditLogService).record(
                eq(4L),
                eq("alice"),
                eq("MC-12345678"),
                eq("JOB_SUBMITTED"),
                eq("JOB"),
                eq(11L),
                isNull(),
                anyString(),
                eq(AuditLogService.SUCCESS));

        verify(auditLogService).record(
                eq(4L),
                eq("alice"),
                eq("MC-12345678"),
                eq("JOB_QUEUED"),
                eq("JOB"),
                eq(11L),
                isNull(),
                anyString(),
                eq(AuditLogService.SUCCESS));
    }

    @Test
    void usersCannotReadAnotherUsersJob() {
        when(jobRepository.findByIdAndOwnerUserId(9L, 4L))
                .thenReturn(Optional.empty());

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> jobService.getForUser(4L, 9L));

        assertEquals(HttpStatus.NOT_FOUND, exception.getStatusCode());
    }

    @Test
    void queueLimitIsEnforced() {
        when(jobRepository.countByStatus(JobStatus.QUEUED))
                .thenReturn(2L);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> jobService.submit(
                        4L,
                        new SubmitJobRequest(
                                "BATCH_SUM",
                                "LOW",
                                null,
                                List.of(1.0))));

        assertEquals(
                HttpStatus.TOO_MANY_REQUESTS,
                exception.getStatusCode());

        verify(jobRepository, never()).save(any());
        verifyNoInteractions(auditLogService);
    }

    @Test
    void claimNextSelectsHighestPriorityQueuedJob() {
        ComputeJob low = queued(
                1L,
                JobPriority.LOW,
                LocalDateTime.now().minusMinutes(5));

        ComputeJob high = queued(
                2L,
                JobPriority.HIGH,
                LocalDateTime.now());

        when(jobRepository.findAllByStatus(JobStatus.QUEUED))
                .thenReturn(List.of(low, high));

        when(jobRepository.findByIdForUpdate(2L))
                .thenReturn(Optional.of(high));

        when(userRepository.findById(4L))
                .thenReturn(Optional.of(owner));

        ComputeJob claimed = jobService.claimNextQueuedJob().orElseThrow();

        assertEquals(2L, claimed.getId());
        assertEquals(JobStatus.RUNNING, claimed.getStatus());
        assertNotNull(claimed.getStartedAt());

        verify(auditLogService).record(
                eq(4L),
                eq("alice"),
                eq("MC-12345678"),
                eq("JOB_STARTED"),
                eq("JOB"),
                eq(2L),
                isNull(),
                anyString(),
                eq(AuditLogService.SUCCESS));
    }

    @Test
    void cancelOnlyAppliesToQueuedJobs() {
        ComputeJob queued = queued(
                3L,
                JobPriority.MEDIUM,
                LocalDateTime.now());

        when(jobRepository.findByIdAndOwnerUserId(3L, 4L))
                .thenReturn(Optional.of(queued));

        when(userRepository.findById(4L))
                .thenReturn(Optional.of(owner));

        JobResponse cancelled = jobService.cancelForUser(4L, 3L);

        assertEquals(JobStatus.CANCELLED, cancelled.status());

        verify(auditLogService).record(
                eq(4L),
                eq("alice"),
                eq("MC-12345678"),
                eq("JOB_CANCELLED"),
                eq("JOB"),
                eq(3L),
                isNull(),
                anyString(),
                eq(AuditLogService.SUCCESS));

        ComputeJob running = queued(
                4L,
                JobPriority.MEDIUM,
                LocalDateTime.now());

        running.setStatus(JobStatus.RUNNING);

        when(jobRepository.findByIdAndOwnerUserId(4L, 4L))
                .thenReturn(Optional.of(running));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> jobService.cancelForUser(4L, 4L));

        assertEquals(
                HttpStatus.CONFLICT,
                exception.getStatusCode());

        assertEquals(JobStatus.RUNNING, running.getStatus());

        // A rejected cancellation must not generate another audit event.
        verify(auditLogService, times(1)).record(
                eq(4L),
                eq("alice"),
                eq("MC-12345678"),
                eq("JOB_CANCELLED"),
                eq("JOB"),
                eq(3L),
                isNull(),
                anyString(),
                eq(AuditLogService.SUCCESS));
    }

    @Test
    void rejectUnsupportedJobType() {
        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> jobService.submit(
                        4L,
                        new SubmitJobRequest(
                                "SHELL",
                                "HIGH",
                                null,
                                List.of())));

        assertEquals(
                HttpStatus.BAD_REQUEST,
                exception.getStatusCode());

        verifyNoInteractions(auditLogService);
    }

    @Test
    void submitNotesSummarizerForOwnedSupportedFile() {
        StoredFile input = storedFile(15L, "notes.doc", 200L);
        when(storedFileRepository.findByIdAndUserId(15L, 4L))
                .thenReturn(Optional.of(input));
        when(jobRepository.countByStatus(JobStatus.QUEUED)).thenReturn(0L);
        when(jobRepository.countByOwnerUserIdAndStatusIn(eq(4L), any()))
                .thenReturn(0L);
        when(jobRepository.save(any(ComputeJob.class)))
                .thenAnswer(invocation -> {
                    ComputeJob job = invocation.getArgument(0);
                    job.setId(21L);
                    return job;
                });
        when(userRepository.findById(4L)).thenReturn(Optional.of(owner));

        JobResponse response = jobService.submit(
                4L,
                new SubmitJobRequest(
                        "NOTES_SUMMARIZER",
                        "LOW",
                        15L,
                        null));

        assertEquals(JobType.NOTES_SUMMARIZER, response.jobType());
        assertEquals("{\"fileId\":15,\"originalFilename\":\"notes.doc\"}",
                response.parameters());
    }

    @Test
    void rejectsUnsupportedFormatForExpenseAnalysis() {
        when(storedFileRepository.findByIdAndUserId(16L, 4L))
                .thenReturn(Optional.of(storedFile(16L, "expenses.txt", 100L)));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> jobService.submit(
                        4L,
                        new SubmitJobRequest(
                                "STUDENT_EXPENSE_ANALYZER",
                                "MEDIUM",
                                16L,
                                null)));

        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
        verify(jobRepository, never()).save(any());
    }

    @Test
    void acceptsFlashcardAndExpenseInputsWithTheirRequiredFormats() {
        when(storedFileRepository.findByIdAndUserId(17L, 4L))
                .thenReturn(Optional.of(storedFile(17L, "cards.docx", 100L)));
        when(storedFileRepository.findByIdAndUserId(18L, 4L))
                .thenReturn(Optional.of(storedFile(18L, "expenses.csv", 200L)));
        when(jobRepository.countByStatus(JobStatus.QUEUED)).thenReturn(0L);
        when(jobRepository.countByOwnerUserIdAndStatusIn(eq(4L), any()))
                .thenReturn(0L);
        when(jobRepository.save(any(ComputeJob.class)))
                .thenAnswer(invocation -> {
                    ComputeJob job = invocation.getArgument(0);
                    job.setId(23L);
                    return job;
                });
        when(userRepository.findById(4L)).thenReturn(Optional.of(owner));

        JobResponse flashcards = jobService.submit(
                4L,
                new SubmitJobRequest(
                        "FLASHCARD_GENERATOR",
                        "MEDIUM",
                        17L,
                        null));
        JobResponse expenses = jobService.submit(
                4L,
                new SubmitJobRequest(
                        "STUDENT_EXPENSE_ANALYZER",
                        "MEDIUM",
                        18L,
                        null));

        assertEquals(JobType.FLASHCARD_GENERATOR, flashcards.jobType());
        assertEquals(JobType.STUDENT_EXPENSE_ANALYZER, expenses.jobType());
    }

    @Test
    void orderedPdfInputsAreValidatedAndStoredInOrder() {
        when(storedFileRepository.findByIdAndUserId(30L, 4L))
                .thenReturn(Optional.of(storedFile(30L, "second.pdf", 200L)));
        when(storedFileRepository.findByIdAndUserId(20L, 4L))
                .thenReturn(Optional.of(storedFile(20L, "first.pdf", 100L)));
        when(jobRepository.countByStatus(JobStatus.QUEUED)).thenReturn(0L);
        when(jobRepository.countByOwnerUserIdAndStatusIn(eq(4L), any()))
                .thenReturn(0L);
        when(jobRepository.save(any(ComputeJob.class)))
                .thenAnswer(invocation -> {
                    ComputeJob job = invocation.getArgument(0);
                    job.setId(22L);
                    return job;
                });
        when(userRepository.findById(4L)).thenReturn(Optional.of(owner));

        JobResponse response = jobService.submit(
                4L,
                new SubmitJobRequest(
                        "DOCUMENT_MERGER",
                        "HIGH",
                        null,
                        null,
                        List.of(30L, 20L),
                        null,
                        null));

        assertEquals(JobType.DOCUMENT_MERGER, response.jobType());
        assertEquals("{\"fileIds\":[30,20]}", response.parameters());
    }

    @Test
    void imagePdfSubmissionValidatesAndStoresOrientation() {
        when(storedFileRepository.findByIdAndUserId(61L, 4L))
                .thenReturn(Optional.of(storedFile(61L, "one.jpg", 100L)));
        when(storedFileRepository.findByIdAndUserId(62L, 4L))
                .thenReturn(Optional.of(storedFile(62L, "two.png", 200L)));
        when(jobRepository.countByStatus(JobStatus.QUEUED)).thenReturn(0L);
        when(jobRepository.countByOwnerUserIdAndStatusIn(eq(4L), any()))
                .thenReturn(0L);
        when(jobRepository.save(any(ComputeJob.class)))
                .thenAnswer(invocation -> {
                    ComputeJob job = invocation.getArgument(0);
                    job.setId(24L);
                    return job;
                });
        when(userRepository.findById(4L)).thenReturn(Optional.of(owner));

        JobResponse response = jobService.submit(
                4L,
                new SubmitJobRequest(
                        "IMAGE_TO_PDF",
                        "MEDIUM",
                        null,
                        null,
                        List.of(61L, 62L),
                        "A4",
                        "landscape"));

        assertEquals(JobType.IMAGE_TO_PDF, response.jobType());
        assertEquals(
                "{\"fileIds\":[61,62],\"pageSize\":\"A4\","
                        + "\"orientation\":\"LANDSCAPE\"}",
                response.parameters());
    }

    @Test
    void rejectsPdfInputOwnedByAnotherUser() {
        when(storedFileRepository.findByIdAndUserId(30L, 4L))
                .thenReturn(Optional.empty());

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> jobService.submit(
                        4L,
                        new SubmitJobRequest(
                                "DOCUMENT_MERGER",
                                "HIGH",
                                null,
                                null,
                                List.of(30L, 20L),
                                null,
                                null)));

        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
        verify(jobRepository, never()).save(any());
    }

    private static ComputeJob queued(
            Long id,
            JobPriority priority,
            LocalDateTime submittedAt) {

        ComputeJob job = new ComputeJob();

        job.setId(id);
        job.setOwnerUserId(4L);
        job.setJobType(JobType.BATCH_SUM);
        job.setPriority(priority);
        job.setStatus(JobStatus.QUEUED);
        job.setSubmittedAt(submittedAt);
        job.setParameters("{\"values\":[1]}");

        return job;
    }

    private static StoredFile storedFile(
            Long id,
            String filename,
            long size) {
        StoredFile file = new StoredFile();
        ReflectionTestUtils.setField(file, "id", id);
        file.setUserId(4L);
        file.setOriginalFilename(filename);
        file.setStoredFilename("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        file.setFileSize(size);
        return file;
    }
}
