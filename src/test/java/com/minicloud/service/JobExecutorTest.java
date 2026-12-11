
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
import java.util.List;
import java.util.Map;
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
    private StoredFileService storedFileService;

    @Mock
    private StudentDocumentProcessor studentDocumentProcessor;

    @Mock
    private StudentExpenseAnalyzer studentExpenseAnalyzer;

    @Mock
    private PdfJobProcessor pdfJobProcessor;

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
                storedFileService,
                studentDocumentProcessor,
                studentExpenseAnalyzer,
                pdfJobProcessor,
                new ObjectMapper(),
                auditLogService,
                1024,
                10 * 1024,
                50 * 1024,
                4);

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

        assertEquals(
                JobStatus.COMPLETED,
                job.getStatus(),
                job.getErrorMessage());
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

    @Test
    void imageToPdfUsesOwnedFilesAndPersistsGeneratedOutput() throws Exception {
        ComputeJob job = runningJob(
                JobType.IMAGE_TO_PDF,
                "{\"fileIds\":[15],\"pageSize\":\"A4\","
                        + "\"orientation\":\"LANDSCAPE\"}");
        StoredFile input = storedFile(15L, "photo.png", 10L);
        StoredFile output = storedFile(40L, "images-to-pdf-8.pdf", 20L);
        when(jobRepository.findById(8L)).thenReturn(Optional.of(job));
        when(userRepository.findById(4L)).thenReturn(Optional.of(owner));
        when(storedFileRepository.findByIdAndUserId(15L, 4L))
                .thenReturn(Optional.of(input));
        when(fileStorageService.readBoundedBytes(
                input.getStoredFilename(), 50 * 1024L))
                .thenReturn(new byte[] {1, 2, 3});
        when(pdfJobProcessor.imagesToPdf(
                anyList(),
                eq("LANDSCAPE")))
                .thenReturn(new PdfJobProcessor.PdfOutput(
                        new byte[] {4, 5}, 1));
        when(storedFileService.saveGeneratedPdf(
                4L,
                "images-to-pdf-8.pdf",
                new byte[] {4, 5}))
                .thenReturn(output);

        jobExecutor.execute(8L);

        assertEquals(
                JobStatus.COMPLETED,
                job.getStatus(),
                job.getErrorMessage());
        assertTrue(job.getResult().contains("\"outputFileId\":40"));
        assertTrue(job.getResult().contains("\"pageCount\":1"));
        verify(storedFileService).saveGeneratedPdf(
                4L,
                "images-to-pdf-8.pdf",
                new byte[] {4, 5});
    }

    @Test
    void newJobCannotReadFileOwnedByAnotherUser() {
        ComputeJob job = runningJob(
                JobType.NOTES_SUMMARIZER,
                "{\"fileId\":99}");
        when(jobRepository.findById(8L)).thenReturn(Optional.of(job));
        when(userRepository.findById(4L)).thenReturn(Optional.of(owner));
        when(storedFileRepository.findByIdAndUserId(99L, 4L))
                .thenReturn(Optional.empty());

        jobExecutor.execute(8L);

        assertEquals(JobStatus.FAILED, job.getStatus());
        assertEquals(
                "The job input file was not found.",
                job.getErrorMessage());
        verify(fileStorageService, never()).readBoundedBytes(anyString(), anyLong());
    }

    @Test
    void flashcardAndExpenseJobsExecuteUsingOwnedInputs() {
        ComputeJob notesJob = runningJob(
                JobType.NOTES_SUMMARIZER,
                "{\"fileId\":15}");
        notesJob.setId(10L);
        ComputeJob flashcardJob = runningJob(
                JobType.FLASHCARD_GENERATOR,
                "{\"fileId\":16}");
        ComputeJob expenseJob = runningJob(
                JobType.STUDENT_EXPENSE_ANALYZER,
                "{\"fileId\":17}");
        expenseJob.setId(9L);
        StoredFile notesInput = storedFile(15L, "notes.md", 8L);
        StoredFile flashcardInput = storedFile(16L, "cards.txt", 10L);
        StoredFile expenseInput = storedFile(17L, "expenses.csv", 20L);
        when(jobRepository.findById(10L))
                .thenReturn(Optional.of(notesJob));
        when(jobRepository.findById(8L))
                .thenReturn(Optional.of(flashcardJob));
        when(jobRepository.findById(9L))
                .thenReturn(Optional.of(expenseJob));
        when(userRepository.findById(4L)).thenReturn(Optional.of(owner));
        when(storedFileRepository.findByIdAndUserId(15L, 4L))
                .thenReturn(Optional.of(notesInput));
        when(storedFileRepository.findByIdAndUserId(16L, 4L))
                .thenReturn(Optional.of(flashcardInput));
        when(storedFileRepository.findByIdAndUserId(17L, 4L))
                .thenReturn(Optional.of(expenseInput));
        when(fileStorageService.readBoundedBytes(
                notesInput.getStoredFilename(), 10 * 1024L))
                .thenReturn(new byte[] {0});
        when(fileStorageService.readBoundedBytes(
                flashcardInput.getStoredFilename(), 10 * 1024L))
                .thenReturn(new byte[] {1});
        when(fileStorageService.readBoundedBytes(
                expenseInput.getStoredFilename(), 10 * 1024L))
                .thenReturn(new byte[] {2});
        when(studentDocumentProcessor.generateFlashcards(
                any(byte[].class),
                eq("cards.txt")))
                .thenReturn(Map.of("cards", List.of()));
        when(studentDocumentProcessor.summarize(
                any(byte[].class),
                eq("notes.md")))
                .thenReturn(Map.of("summary", "Important topic."));
        when(studentExpenseAnalyzer.analyze(any(byte[].class)))
                .thenReturn(Map.of("totalExpenses", "1.00"));

        jobExecutor.execute(10L);
        jobExecutor.execute(8L);
        jobExecutor.execute(9L);

        assertEquals(JobStatus.COMPLETED, notesJob.getStatus());
        assertTrue(notesJob.getResult().contains("Important topic."));
        assertEquals(JobStatus.COMPLETED, flashcardJob.getStatus());
        assertTrue(flashcardJob.getResult().contains("\"cards\":[]"));
        assertEquals(JobStatus.COMPLETED, expenseJob.getStatus());
        assertTrue(expenseJob.getResult().contains("\"totalExpenses\":\"1.00\""));
    }

    @Test
    void documentMergerPersistsPdfResultAndPageCount() throws Exception {
        ComputeJob job = runningJob(
                JobType.DOCUMENT_MERGER,
                "{\"fileIds\":[31,32]}");
        StoredFile first = storedFile(31L, "first.pdf", 10L);
        StoredFile second = storedFile(32L, "second.pdf", 20L);
        StoredFile output = storedFile(41L, "merged-document-8.pdf", 30L);
        when(jobRepository.findById(8L)).thenReturn(Optional.of(job));
        when(userRepository.findById(4L)).thenReturn(Optional.of(owner));
        when(storedFileRepository.findByIdAndUserId(31L, 4L))
                .thenReturn(Optional.of(first));
        when(storedFileRepository.findByIdAndUserId(32L, 4L))
                .thenReturn(Optional.of(second));
        when(fileStorageService.readBoundedBytes(anyString(), eq(50 * 1024L)))
                .thenReturn(new byte[] {1}, new byte[] {2});
        when(pdfJobProcessor.mergePdfs(anyList()))
                .thenReturn(new PdfJobProcessor.PdfOutput(
                        new byte[] {3, 4},
                        3));
        when(storedFileService.saveGeneratedPdf(
                4L,
                "merged-document-8.pdf",
                new byte[] {3, 4}))
                .thenReturn(output);

        jobExecutor.execute(8L);

        assertEquals(JobStatus.COMPLETED, job.getStatus(), job.getErrorMessage());
        assertTrue(job.getResult().contains("\"pageCount\":3"));
        verify(pdfJobProcessor).mergePdfs(anyList());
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

    private static StoredFile storedFile(
            Long id,
            String filename,
            long size) {
        StoredFile file = new StoredFile();
        ReflectionTestUtils.setField(file, "id", id);
        file.setUserId(4L);
        file.setOriginalFilename(filename);
        file.setStoredFilename("stored-" + id);
        file.setFileSize(size);
        return file;
    }
}
