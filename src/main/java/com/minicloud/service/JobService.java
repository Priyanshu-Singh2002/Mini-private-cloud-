
package com.minicloud.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.minicloud.dto.JobResponse;
import com.minicloud.dto.SubmitJobRequest;
import com.minicloud.entity.AppUser;
import com.minicloud.entity.ComputeJob;
import com.minicloud.entity.StoredFile;
import com.minicloud.job.JobPriority;
import com.minicloud.job.JobQueuePolicy;
import com.minicloud.job.JobStatus;
import com.minicloud.job.JobType;
import com.minicloud.repository.AppUserRepository;
import com.minicloud.repository.ComputeJobRepository;
import com.minicloud.repository.StoredFileRepository;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class JobService {

    static final String RESTART_FAILURE_MESSAGE =
            "Job was interrupted by an application restart and marked failed.";

    private final ComputeJobRepository jobRepository;
    private final AppUserRepository userRepository;
    private final StoredFileRepository storedFileRepository;
    private final ObjectMapper objectMapper;
    private final AuditLogService auditLogService;
    private final int maxQueuedGlobal;
    private final int maxActivePerUser;
    private final long maxInputBytes;
    private final int maxBatchValues;
    private final long maxDocumentInputBytes;
    private final long maxCombinedPdfInputBytes;
    private final int maxFilesPerJob;

    public JobService(
            ComputeJobRepository jobRepository,
            AppUserRepository userRepository,
            StoredFileRepository storedFileRepository,
            ObjectMapper objectMapper,
            AuditLogService auditLogService,
            @Value("${app.jobs.max-queued-global:50}") int maxQueuedGlobal,
            @Value("${app.jobs.max-active-per-user:10}") int maxActivePerUser,
            @Value("${app.jobs.max-input-bytes:1048576}") long maxInputBytes,
            @Value("${app.jobs.max-batch-values:2000}") int maxBatchValues,
            @Value("${app.jobs.max-document-input-bytes:10485760}")
                    long maxDocumentInputBytes,
            @Value("${app.jobs.max-combined-pdf-input-bytes:52428800}")
                    long maxCombinedPdfInputBytes,
            @Value("${app.jobs.max-files-per-job:20}") int maxFilesPerJob) {

        this.jobRepository = jobRepository;
        this.userRepository = userRepository;
        this.storedFileRepository = storedFileRepository;
        this.objectMapper = objectMapper;
        this.auditLogService = auditLogService;
        this.maxQueuedGlobal = maxQueuedGlobal;
        this.maxActivePerUser = maxActivePerUser;
        this.maxInputBytes = maxInputBytes;
        this.maxBatchValues = maxBatchValues;
        this.maxDocumentInputBytes = maxDocumentInputBytes;
        this.maxCombinedPdfInputBytes = maxCombinedPdfInputBytes;
        this.maxFilesPerJob = maxFilesPerJob;
    }

    @Transactional
    public JobResponse submit(Long userId, SubmitJobRequest request) {
        if (request == null || request.jobType() == null
                || request.jobType().isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "jobType is required.");
        }

        JobType jobType = parseJobType(request.jobType());
        JobPriority priority = parsePriority(request.priority());
        String parameters = validateAndSerializeParameters(userId, jobType, request);

        long queuedGlobal = jobRepository.countByStatus(JobStatus.QUEUED);
        if (queuedGlobal >= maxQueuedGlobal) {
            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "The job queue is full. Try again later.");
        }

        long userActive = jobRepository.countByOwnerUserIdAndStatusIn(
                userId,
                List.of(JobStatus.QUEUED, JobStatus.RUNNING));

        if (userActive >= maxActivePerUser) {
            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "You already have the maximum number of active jobs.");
        }

        ComputeJob job = new ComputeJob();
        job.setOwnerUserId(userId);
        job.setJobType(jobType);
        job.setPriority(priority);
        job.setStatus(JobStatus.QUEUED);
        job.setParameters(parameters);
        job.setSubmittedAt(LocalDateTime.now());

        ComputeJob savedJob = jobRepository.save(job);

        recordJobAudit(
                savedJob,
                "JOB_SUBMITTED",
                "Job submitted: " + jobType + " with " + priority + " priority.",
                AuditLogService.SUCCESS);

        recordJobAudit(
                savedJob,
                "JOB_QUEUED",
                "Job added to the execution queue: " + jobType + ".",
                AuditLogService.SUCCESS);

        return toResponse(savedJob);
    }

    @Transactional(readOnly = true)
    public List<JobResponse> listForUser(Long userId) {
        return jobRepository
                .findAllByOwnerUserIdOrderBySubmittedAtDesc(userId)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public JobResponse getForUser(Long userId, Long jobId) {
        ComputeJob job = jobRepository.findByIdAndOwnerUserId(jobId, userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Job not found."));

        return toResponse(job);
    }

    @Transactional(readOnly = true)
    public List<JobResponse> listAllForAdmin() {
        return jobRepository.findAllByOrderBySubmittedAtDesc()
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional
    public JobResponse cancelForUser(Long userId, Long jobId) {
        ComputeJob job = jobRepository.findByIdAndOwnerUserId(jobId, userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Job not found."));

        if (job.getStatus() == JobStatus.QUEUED) {
            job.setStatus(JobStatus.CANCELLED);
            job.setCompletedAt(LocalDateTime.now());
            job.setErrorMessage("Cancelled by owner before execution started.");

            recordJobAudit(
                    job,
                    "JOB_CANCELLED",
                    "Job cancelled by its owner before execution started.",
                    AuditLogService.SUCCESS);

            return toResponse(job);
        }

        if (job.getStatus() == JobStatus.RUNNING) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "A running job cannot be cancelled in this prototype.");
        }

        throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "Only queued jobs can be cancelled.");
    }

    @Transactional
    public Optional<ComputeJob> claimNextQueuedJob() {
        List<ComputeJob> queued =
                jobRepository.findAllByStatus(JobStatus.QUEUED);

        Optional<ComputeJob> selected = JobQueuePolicy.selectNext(queued);

        if (selected.isEmpty() || selected.get().getId() == null) {
            return Optional.empty();
        }

        ComputeJob locked = jobRepository
                .findByIdForUpdate(selected.get().getId())
                .orElse(null);

        if (locked == null || locked.getStatus() != JobStatus.QUEUED) {
            return Optional.empty();
        }

        locked.setStatus(JobStatus.RUNNING);
        locked.setStartedAt(LocalDateTime.now());
        locked.setErrorMessage(null);

        recordJobAudit(
                locked,
                "JOB_STARTED",
                "Job execution started: " + locked.getJobType() + ".",
                AuditLogService.SUCCESS);

        return Optional.of(locked);
    }

    @Transactional
    public void requeueIfRunning(Long jobId) {
        ComputeJob job = jobRepository.findByIdForUpdate(jobId).orElse(null);

        if (job == null || job.getStatus() != JobStatus.RUNNING) {
            return;
        }

        job.setStatus(JobStatus.QUEUED);
        job.setStartedAt(null);
    }

    @Transactional
    public int failOrphanedRunningJobs() {
        return jobRepository.failOrphanedRunningJobs(RESTART_FAILURE_MESSAGE);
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

    JobResponse toResponse(ComputeJob job) {
        String username = userRepository.findById(job.getOwnerUserId())
                .map(AppUser::getUsername)
                .orElse("unknown");

        return new JobResponse(
                job.getId(),
                job.getOwnerUserId(),
                username,
                job.getJobType(),
                job.getPriority(),
                job.getStatus(),
                job.getParameters(),
                job.getSubmittedAt(),
                job.getStartedAt(),
                job.getCompletedAt(),
                job.getResult(),
                job.getErrorMessage());
    }

    private String validateAndSerializeParameters(
            Long userId,
            JobType jobType,
            SubmitJobRequest request) {

        Map<String, Object> payload = new LinkedHashMap<>();

        switch (jobType) {
            case TEXT_STATS, CSV_STATS -> {
                StoredFile storedFile = requiredOwnedFile(
                        userId,
                        request.fileId());
                validateFileSize(storedFile, maxInputBytes);
                payload.put("fileId", storedFile.getId());
                payload.put(
                        "originalFilename",
                        storedFile.getOriginalFilename());
            }
            case NOTES_SUMMARIZER, FLASHCARD_GENERATOR -> {
                StoredFile storedFile = requiredOwnedFile(
                        userId,
                        request.fileId());
                validateExtension(
                        storedFile,
                        Set.of("txt", "md", "pdf", "doc", "docx"));
                validateFileSize(storedFile, maxDocumentInputBytes);
                payload.put("fileId", storedFile.getId());
                payload.put(
                        "originalFilename",
                        storedFile.getOriginalFilename());
            }
            case STUDENT_EXPENSE_ANALYZER -> {
                StoredFile storedFile = requiredOwnedFile(
                        userId,
                        request.fileId());
                validateExtension(storedFile, Set.of("csv"));
                validateFileSize(storedFile, maxDocumentInputBytes);
                payload.put("fileId", storedFile.getId());
                payload.put(
                        "originalFilename",
                        storedFile.getOriginalFilename());
            }
            case IMAGE_TO_PDF -> {
                List<StoredFile> files = requiredOwnedFiles(
                        userId,
                        request.fileIds(),
                        1,
                        Set.of("jpg", "jpeg", "png"));
                validateCombinedSize(files, maxCombinedPdfInputBytes);

                String pageSize = request.pageSize() == null
                        || request.pageSize().isBlank()
                        ? "A4"
                        : request.pageSize().trim().toUpperCase(Locale.ROOT);
                if (!"A4".equals(pageSize)) {
                    throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST,
                            "IMAGE_TO_PDF supports A4 page size only.");
                }

                String orientation = request.orientation() == null
                        || request.orientation().isBlank()
                        ? "PORTRAIT"
                        : request.orientation().trim().toUpperCase(Locale.ROOT);
                if (!Set.of("PORTRAIT", "LANDSCAPE").contains(orientation)) {
                    throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST,
                            "Orientation must be PORTRAIT or LANDSCAPE.");
                }

                payload.put(
                        "fileIds",
                        files.stream().map(StoredFile::getId).toList());
                payload.put("pageSize", pageSize);
                payload.put("orientation", orientation);
            }
            case DOCUMENT_MERGER -> {
                List<StoredFile> files = requiredOwnedFiles(
                        userId,
                        request.fileIds(),
                        2,
                        Set.of("pdf"));
                validateCombinedSize(files, maxCombinedPdfInputBytes);
                payload.put(
                        "fileIds",
                        files.stream().map(StoredFile::getId).toList());
            }
            case BATCH_SUM -> {
                if (request.values() == null || request.values().isEmpty()) {
                    throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST,
                            "values are required for BATCH_SUM jobs.");
                }

                if (request.values().size() > maxBatchValues) {
                    throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST,
                            "BATCH_SUM accepts at most "
                                    + maxBatchValues
                                    + " numbers.");
                }

                for (Double value : request.values()) {
                    if (value == null || !Double.isFinite(value)) {
                        throw new ResponseStatusException(
                                HttpStatus.BAD_REQUEST,
                                "BATCH_SUM values must be finite numbers.");
                    }
                }

                payload.put("values", request.values());
            }
        }

        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Job parameters could not be stored.");
        }
    }

    private StoredFile requiredOwnedFile(Long userId, Long fileId) {
        if (fileId == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "fileId is required for this job type.");
        }

        return storedFileRepository.findByIdAndUserId(fileId, userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "The selected file was not found in your storage."));
    }

    private List<StoredFile> requiredOwnedFiles(
            Long userId,
            List<Long> fileIds,
            int minimumCount,
            Set<String> allowedExtensions) {
        if (fileIds == null || fileIds.size() < minimumCount) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    minimumCount == 1
                            ? "Select at least one input file."
                            : "Select at least two input files.");
        }
        if (fileIds.size() > maxFilesPerJob) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "This job accepts at most " + maxFilesPerJob + " files.");
        }

        Set<Long> uniqueIds = new HashSet<>();
        List<StoredFile> files = new ArrayList<>();
        for (Long fileId : fileIds) {
            if (fileId == null || !uniqueIds.add(fileId)) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Input file selections must be valid and unique.");
            }

            StoredFile file = requiredOwnedFile(userId, fileId);
            validateExtension(file, allowedExtensions);
            validateFileSize(file, maxCombinedPdfInputBytes);
            files.add(file);
        }
        return files;
    }

    private static void validateExtension(
            StoredFile file,
            Set<String> allowedExtensions) {
        String filename = file.getOriginalFilename();
        int separator = filename == null ? -1 : filename.lastIndexOf('.');
        String extension = separator < 0
                ? ""
                : filename.substring(separator + 1).toLowerCase(Locale.ROOT);
        if (!allowedExtensions.contains(extension)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "The selected file format is not supported for this job.");
        }
    }

    private static void validateFileSize(StoredFile file, long maxBytes) {
        if (file.getFileSize() != null && file.getFileSize() > maxBytes) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "The selected file exceeds the job input size limit.");
        }
    }

    private static void validateCombinedSize(
            List<StoredFile> files,
            long maxCombinedBytes) {
        long totalBytes = 0L;
        for (StoredFile file : files) {
            long size = file.getFileSize() == null ? 0L : file.getFileSize();
            if (size > maxCombinedBytes - totalBytes) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "The selected files exceed the combined job input size limit.");
            }
            totalBytes += size;
        }
    }

    private static JobType parseJobType(String value) {
        try {
            return JobType.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Unsupported job type.");
        }
    }

    private static JobPriority parsePriority(String value) {
        if (value == null || value.isBlank()) {
            return JobPriority.MEDIUM;
        }

        try {
            return JobPriority.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Priority must be HIGH, MEDIUM or LOW.");
        }
    }
}
