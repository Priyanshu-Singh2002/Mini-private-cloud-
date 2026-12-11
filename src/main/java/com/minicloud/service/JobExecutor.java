
package com.minicloud.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.minicloud.entity.AppUser;
import com.minicloud.entity.ComputeJob;
import com.minicloud.entity.StoredFile;
import com.minicloud.job.JobStatus;
import com.minicloud.job.JobType;
import com.minicloud.repository.AppUserRepository;
import com.minicloud.repository.ComputeJobRepository;
import com.minicloud.repository.StoredFileRepository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class JobExecutor {

    private final ComputeJobRepository jobRepository;
    private final AppUserRepository userRepository;
    private final StoredFileRepository storedFileRepository;
    private final FileStorageService fileStorageService;
    private final StoredFileService storedFileService;
    private final StudentDocumentProcessor studentDocumentProcessor;
    private final StudentExpenseAnalyzer studentExpenseAnalyzer;
    private final PdfJobProcessor pdfJobProcessor;
    private final ObjectMapper objectMapper;
    private final AuditLogService auditLogService;
    private final long maxInputBytes;
    private final long maxDocumentInputBytes;
    private final long maxCombinedPdfInputBytes;
    private final int maxFilesPerJob;

    public JobExecutor(
            ComputeJobRepository jobRepository,
            AppUserRepository userRepository,
            StoredFileRepository storedFileRepository,
            FileStorageService fileStorageService,
            StoredFileService storedFileService,
            StudentDocumentProcessor studentDocumentProcessor,
            StudentExpenseAnalyzer studentExpenseAnalyzer,
            PdfJobProcessor pdfJobProcessor,
            ObjectMapper objectMapper,
            AuditLogService auditLogService,
            @Value("${app.jobs.max-input-bytes:1048576}") long maxInputBytes,
            @Value("${app.jobs.max-document-input-bytes:10485760}")
                    long maxDocumentInputBytes,
            @Value("${app.jobs.max-combined-pdf-input-bytes:52428800}")
                    long maxCombinedPdfInputBytes,
            @Value("${app.jobs.max-files-per-job:20}") int maxFilesPerJob) {

        this.jobRepository = jobRepository;
        this.userRepository = userRepository;
        this.storedFileRepository = storedFileRepository;
        this.fileStorageService = fileStorageService;
        this.storedFileService = storedFileService;
        this.studentDocumentProcessor = studentDocumentProcessor;
        this.studentExpenseAnalyzer = studentExpenseAnalyzer;
        this.pdfJobProcessor = pdfJobProcessor;
        this.objectMapper = objectMapper;
        this.auditLogService = auditLogService;
        this.maxInputBytes = maxInputBytes;
        this.maxDocumentInputBytes = maxDocumentInputBytes;
        this.maxCombinedPdfInputBytes = maxCombinedPdfInputBytes;
        this.maxFilesPerJob = maxFilesPerJob;
    }

    @Transactional
    public void execute(Long jobId) {
        ComputeJob job = jobRepository.findById(jobId).orElse(null);

        if (job == null || job.getStatus() != JobStatus.RUNNING) {
            return;
        }

        try {
            String result = runJob(job);

            job.setStatus(JobStatus.COMPLETED);
            job.setResult(result);
            job.setErrorMessage(null);
            job.setCompletedAt(LocalDateTime.now());

            recordJobAudit(
                    job,
                    "JOB_COMPLETED",
                    "Job completed successfully: " + job.getJobType() + ".",
                    AuditLogService.SUCCESS);

        } catch (Exception ex) {
            String errorMessage = safeMessage(ex);

            job.setStatus(JobStatus.FAILED);
            job.setErrorMessage(errorMessage);
            job.setCompletedAt(LocalDateTime.now());

            recordJobAudit(
                    job,
                    "JOB_FAILED",
                    "Job execution failed: " + errorMessage,
                    AuditLogService.FAILURE);
        }
    }

    private void recordJobAudit(
            ComputeJob job,
            String action,
            String description,
            String outcome) {

        AppUser actor = userRepository.findById(job.getOwnerUserId())
                .orElse(null);

        auditLogService.record(
                job.getOwnerUserId(),
                actor != null ? actor.getUsername() : null,
                actor != null ? actor.getUniqueUserId() : null,
                action,
                "JOB",
                job.getId(),
                null,
                description,
                outcome);
    }

    private String runJob(ComputeJob job) throws Exception {
        JsonNode parameters = objectMapper.readTree(
                job.getParameters() == null ? "{}" : job.getParameters());

        if (job.getJobType() == JobType.TEXT_STATS) {
            String text = readOwnedFileText(job, parameters);
            return objectMapper.writeValueAsString(textStats(text));
        }

        if (job.getJobType() == JobType.CSV_STATS) {
            String text = readOwnedFileText(job, parameters);
            return objectMapper.writeValueAsString(csvStats(text));
        }

        if (job.getJobType() == JobType.BATCH_SUM) {
            return objectMapper.writeValueAsString(batchSum(parameters));
        }

        if (job.getJobType() == JobType.NOTES_SUMMARIZER) {
            StoredFile input = ownedFile(
                    job,
                    parameters.path("fileId").asLong(),
                    Set.of("txt", "md", "pdf", "doc", "docx"));
            byte[] content = readOwnedFileBytes(
                    input,
                    maxDocumentInputBytes);
            return objectMapper.writeValueAsString(
                    studentDocumentProcessor.summarize(
                            content,
                            input.getOriginalFilename()));
        }

        if (job.getJobType() == JobType.FLASHCARD_GENERATOR) {
            StoredFile input = ownedFile(
                    job,
                    parameters.path("fileId").asLong(),
                    Set.of("txt", "md", "pdf", "doc", "docx"));
            byte[] content = readOwnedFileBytes(
                    input,
                    maxDocumentInputBytes);
            return objectMapper.writeValueAsString(
                    studentDocumentProcessor.generateFlashcards(
                            content,
                            input.getOriginalFilename()));
        }

        if (job.getJobType() == JobType.STUDENT_EXPENSE_ANALYZER) {
            StoredFile input = ownedFile(
                    job,
                    parameters.path("fileId").asLong(),
                    Set.of("csv"));
            byte[] content = readOwnedFileBytes(
                    input,
                    maxDocumentInputBytes);
            return objectMapper.writeValueAsString(
                    studentExpenseAnalyzer.analyze(content));
        }

        if (job.getJobType() == JobType.IMAGE_TO_PDF) {
            List<StoredFile> inputFiles = ownedFiles(
                    job,
                    parameters.path("fileIds"),
                    Set.of("jpg", "jpeg", "png"));
            List<byte[]> images = readOwnedFiles(inputFiles);
            PdfJobProcessor.PdfOutput output = pdfJobProcessor.imagesToPdf(
                    images,
                    parameters.path("orientation").asText());
            return savePdfResult(job, output, "images-to-pdf");
        }

        if (job.getJobType() == JobType.DOCUMENT_MERGER) {
            List<StoredFile> inputFiles = ownedFiles(
                    job,
                    parameters.path("fileIds"),
                    Set.of("pdf"));
            PdfJobProcessor.PdfOutput output =
                    pdfJobProcessor.mergePdfs(readOwnedFiles(inputFiles));
            return savePdfResult(job, output, "merged-document");
        }

        throw new IllegalArgumentException("Unsupported job type.");
    }

    private String savePdfResult(
            ComputeJob job,
            PdfJobProcessor.PdfOutput output,
            String filenamePrefix) throws Exception {
        StoredFile savedFile = storedFileService.saveGeneratedPdf(
                job.getOwnerUserId(),
                filenamePrefix + "-" + job.getId() + ".pdf",
                output.content());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("outputFileId", savedFile.getId());
        result.put("outputFilename", savedFile.getOriginalFilename());
        result.put("pageCount", output.pageCount());
        return objectMapper.writeValueAsString(result);
    }

    private List<StoredFile> ownedFiles(
            ComputeJob job,
            JsonNode fileIds,
            Set<String> allowedExtensions) {
        if (!fileIds.isArray()
                || fileIds.isEmpty()
                || fileIds.size() > maxFilesPerJob) {
            throw new IllegalArgumentException(
                    "The job input file selection is invalid.");
        }

        List<StoredFile> files = new ArrayList<>();
        long totalBytes = 0L;
        for (JsonNode node : fileIds) {
            if (!node.canConvertToLong() || node.asLong() <= 0) {
                throw new IllegalArgumentException(
                        "The job input file selection is invalid.");
            }
            StoredFile file = ownedFile(
                    job,
                    node.asLong(),
                    allowedExtensions);
            long fileSize = file.getFileSize() == null
                    ? 0L
                    : file.getFileSize();
            if (fileSize > maxCombinedPdfInputBytes - totalBytes) {
                throw new IllegalArgumentException(
                        "The selected files exceed the combined job input size limit.");
            }
            totalBytes += fileSize;
            files.add(file);
        }
        return files;
    }

    private List<byte[]> readOwnedFiles(List<StoredFile> files) {
        List<byte[]> contents = new ArrayList<>();
        long totalBytes = 0L;
        for (StoredFile file : files) {
            byte[] content = readOwnedFileBytes(
                    file,
                    maxCombinedPdfInputBytes);
            if (content.length > maxCombinedPdfInputBytes - totalBytes) {
                throw new IllegalArgumentException(
                        "The selected files exceed the combined job input size limit.");
            }
            totalBytes += content.length;
            contents.add(content);
        }
        return contents;
    }

    private StoredFile ownedFile(
            ComputeJob job,
            long fileId,
            Set<String> allowedExtensions) {
        if (fileId <= 0) {
            throw new IllegalArgumentException("fileId is required.");
        }
        StoredFile file = storedFileRepository
                .findByIdAndUserId(fileId, job.getOwnerUserId())
                .orElseThrow(() -> new IllegalArgumentException(
                        "The job input file was not found."));
        String filename = file.getOriginalFilename();
        int separator = filename == null ? -1 : filename.lastIndexOf('.');
        String extension = separator < 0
                ? ""
                : filename.substring(separator + 1)
                        .toLowerCase(java.util.Locale.ROOT);
        if (!allowedExtensions.contains(extension)) {
            throw new IllegalArgumentException(
                    "The job input file format is not supported.");
        }
        return file;
    }

    private byte[] readOwnedFileBytes(
            StoredFile storedFile,
            long maxBytes) {
        return fileStorageService.readBoundedBytes(
                storedFile.getStoredFilename(),
                maxBytes);
    }

    private String readOwnedFileText(
            ComputeJob job,
            JsonNode parameters) {

        if (parameters.path("fileId").isMissingNode()) {
            throw new IllegalArgumentException("fileId is required.");
        }

        long fileId = parameters.path("fileId").asLong();

        StoredFile storedFile = storedFileRepository
                .findByIdAndUserId(fileId, job.getOwnerUserId())
                .orElseThrow(() -> new IllegalArgumentException(
                        "The job input file was not found."));

        return fileStorageService.readBoundedText(
                storedFile.getStoredFilename(),
                maxInputBytes);
    }

    private static Map<String, Object> textStats(String text) {
        String value = text == null ? "" : text;

        int lineCount = value.isEmpty()
                ? 0
                : value.split("\\R", -1).length;

        String trimmed = value.trim();

        int wordCount = trimmed.isEmpty()
                ? 0
                : trimmed.split("\\s+").length;

        Map<String, Object> result = new LinkedHashMap<>();

        result.put("lineCount", lineCount);
        result.put("wordCount", wordCount);
        result.put("characterCount", value.length());

        return result;
    }

    private static Map<String, Object> csvStats(String text) {
        String value = text == null ? "" : text;

        String[] lines = value.isEmpty()
                ? new String[0]
                : value.split("\\R", -1);

        int rowCount = 0;
        int columnCount = 0;
        int emptyCells = 0;

        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }

            String[] cells = line.split(",", -1);

            if (columnCount == 0) {
                columnCount = cells.length;
            }

            rowCount++;

            for (String cell : cells) {
                if (cell == null || cell.isBlank()) {
                    emptyCells++;
                }
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();

        result.put("rowCount", rowCount);
        result.put("columnCount", columnCount);
        result.put("emptyCellCount", emptyCells);

        return result;
    }

    private static Map<String, Object> batchSum(JsonNode parameters) {
        JsonNode values = parameters.path("values");

        if (!values.isArray() || values.isEmpty()) {
            throw new IllegalArgumentException(
                    "BATCH_SUM requires a values array.");
        }

        double sum = 0.0;
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        int count = 0;

        for (JsonNode node : values) {
            if (!node.isNumber() || !Double.isFinite(node.asDouble())) {
                throw new IllegalArgumentException(
                        "BATCH_SUM values must be finite numbers.");
            }

            double number = node.asDouble();

            sum += number;
            min = Math.min(min, number);
            max = Math.max(max, number);
            count++;
        }

        Map<String, Object> result = new LinkedHashMap<>();

        result.put("count", count);
        result.put("sum", sum);
        result.put("min", min);
        result.put("max", max);

        return result;
    }

    private static String safeMessage(Exception ex) {
        String message = ex.getMessage();

        if (message == null || message.isBlank()) {
            return "Job execution failed.";
        }

        return message.substring(0, Math.min(message.length(), 500));
    }
}
