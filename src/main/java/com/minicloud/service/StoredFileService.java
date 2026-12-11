package com.minicloud.service;

import com.minicloud.entity.AppUser;
import com.minicloud.entity.StoredFile;
import com.minicloud.repository.AppUserRepository;
import com.minicloud.repository.StoredFileRepository;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Service
public class StoredFileService {

    public static final long MAX_EDITOR_FILE_BYTES = 5L * 1024 * 1024;
    public static final long MIN_ZIP_COMPRESS_BYTES = 50L * 1024 * 1024;
    public static final long MAX_FOLDER_UPLOAD_BYTES = 1024L * 1024 * 1024;
    private static final int DEFAULT_ZIP_COMPRESSION_LEVEL = 6;

    private static final Logger logger =
            LoggerFactory.getLogger(StoredFileService.class);
    private static final Map<String, String> EDITABLE_CONTENT_TYPES = Map.ofEntries(
            Map.entry("txt", "text/plain;charset=UTF-8"),
            Map.entry("md", "text/markdown;charset=UTF-8"),
            Map.entry("csv", "text/csv;charset=UTF-8"),
            Map.entry("json", "application/json;charset=UTF-8"),
            Map.entry("xml", "application/xml;charset=UTF-8"),
            Map.entry("html", "text/html;charset=UTF-8"),
            Map.entry("css", "text/css;charset=UTF-8"),
            Map.entry("js", "text/javascript;charset=UTF-8"),
            Map.entry("jsx", "text/jsx;charset=UTF-8"),
            Map.entry("java", "text/x-java-source;charset=UTF-8"),
            Map.entry("py", "text/x-python;charset=UTF-8"),
            Map.entry("sql", "application/sql;charset=UTF-8"),
            Map.entry("yaml", "text/yaml;charset=UTF-8"),
            Map.entry("yml", "text/yaml;charset=UTF-8"),
            Map.entry("properties", "text/plain;charset=UTF-8"));
    private static final Set<String> IMAGE_EXTENSIONS = Set.of(
            "3fr", "arw", "avif", "bmp", "cr2", "cr3", "dng",
            "erf", "gif", "heic", "heif", "ico", "jfif", "jpeg",
            "jpg", "kdc", "mos", "mrw", "nef", "nrw", "orf", "pef",
            "png", "raf", "raw", "rw2", "srw", "svg", "tif", "tiff",
            "webp");

    private final StoredFileRepository storedFileRepository;
    private final FileStorageService fileStorageService;
    private final StorageQuotaService storageQuotaService;
    private final AppUserRepository userRepository;
    private final AuditLogService auditLogService;
    private final StoredFileService self;

    public StoredFileService(
            StoredFileRepository storedFileRepository,
            FileStorageService fileStorageService,
            StorageQuotaService storageQuotaService,
            AppUserRepository userRepository,
            AuditLogService auditLogService,
            @Lazy StoredFileService self) {
        this.storedFileRepository = storedFileRepository;
        this.fileStorageService = fileStorageService;
        this.storageQuotaService = storageQuotaService;
        this.userRepository = userRepository;
        this.auditLogService = auditLogService;
        this.self = self == null ? this : self;
    }

    public StoredFile uploadFile(Long userId, MultipartFile file) {
        String originalFilename = file == null ? null : file.getOriginalFilename();

        try {
            if (userId == null) {
                throw new IllegalArgumentException(
                        "Authenticated user is required.");
            }

            if (file == null || file.isEmpty()) {
                throw new IllegalArgumentException(
                        "Please select a non-empty file.");
            }

            if (originalFilename == null || originalFilename.isBlank()) {
                throw new IllegalArgumentException(
                        "Filename is required.");
            }

            String contentType = file.getContentType();

            if (contentType == null || contentType.isBlank()) {
                contentType = "application/octet-stream";
            }

            synchronized (storageQuotaService.lockForUser(userId)) {
                return self.storeWithinQuota(
                        userId,
                        file,
                        originalFilename,
                        contentType);
            }
        } catch (RuntimeException ex) {
            auditFile(
                    userId,
                    null,
                    fileName(originalFilename),
                    "FILE_UPLOADED",
                    "File upload failed. " + safeReason(ex),
                    AuditLogService.FAILURE);
            throw ex;
        }
    }

    @Transactional
    public StoredFile storeWithinQuota(
            Long userId,
            MultipartFile file,
            String originalFilename,
            String contentType) {

        storageQuotaService.enforceQuotaForUpload(userId, file.getSize());

        String storedFilename = fileStorageService.storeFile(file);
        try {
            StoredFile storedFile = new StoredFile();
            storedFile.setUserId(userId);
            storedFile.setOriginalFilename(
                    Path.of(originalFilename).getFileName().toString());
            storedFile.setStoredFilename(storedFilename);
            storedFile.setContentType(contentType);
            storedFile.setFileSize(file.getSize());

            StoredFile saved = storedFileRepository.save(storedFile);
            auditFile(
                    userId,
                    saved.getId(),
                    saved.getOriginalFilename(),
                    "FILE_UPLOADED",
                    "Uploaded file " + saved.getOriginalFilename() + ".",
                    AuditLogService.SUCCESS);
            return saved;
        } catch (RuntimeException ex) {
            // Avoid leaving an orphaned file if metadata saving fails.
            try {
                fileStorageService.deleteFile(storedFilename);
            } catch (RuntimeException cleanupException) {
                ex.addSuppressed(cleanupException);
            }
            throw ex;
        }
    }

    public StoredFile saveTextFile(
            Long userId,
            String originalFilename,
            byte[] content) {
        try {
            if (userId == null) {
                throw new IllegalArgumentException(
                        "Authenticated user is required.");
            }
            if (originalFilename == null
                    || originalFilename.isBlank()
                    || originalFilename.contains("/")
                    || originalFilename.contains("\\")
                    || originalFilename.contains("..")) {
                throw new IllegalArgumentException("Invalid filename.");
            }
            if (content == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "File content is required.");
            }
            if (content.length > MAX_EDITOR_FILE_BYTES) {
                throw new ResponseStatusException(
                        HttpStatus.CONTENT_TOO_LARGE,
                        "Text files up to 5 MiB can be saved from the editor.");
            }

            String contentType = editableContentType(originalFilename);
            validateUtf8(content);
            synchronized (storageQuotaService.lockForUser(userId)) {
                return self.storeTextFileWithinQuota(
                        userId,
                        originalFilename,
                        contentType,
                        content);
            }
        } catch (RuntimeException ex) {
            auditFile(
                    userId,
                    null,
                    originalFilename,
                    "FILE_UPLOADED",
                    "Save As failed. " + safeReason(ex),
                    AuditLogService.FAILURE);
            throw ex;
        }
    }

    public StoredFile saveGeneratedPdf(
            Long userId,
            String originalFilename,
            byte[] content) {
        if (userId == null) {
            throw new IllegalArgumentException(
                    "Authenticated user is required.");
        }
        if (originalFilename == null
                || !originalFilename.toLowerCase(Locale.ROOT).endsWith(".pdf")
                || originalFilename.contains("/")
                || originalFilename.contains("\\")
                || originalFilename.contains("..")) {
            throw new IllegalArgumentException("Invalid PDF filename.");
        }
        if (content == null || content.length == 0) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Generated PDF content is required.");
        }

        synchronized (storageQuotaService.lockForUser(userId)) {
            return self.storeGeneratedPdfWithinQuota(
                    userId,
                    originalFilename,
                    content);
        }
    }

    @Transactional
    public StoredFile storeGeneratedPdfWithinQuota(
            Long userId,
            String originalFilename,
            byte[] content) {
        storageQuotaService.enforceQuotaForUpload(userId, content.length);
        String storedFilename = fileStorageService.storeBytes(
                originalFilename,
                content);
        return persistStoredFile(
                userId,
                originalFilename,
                "application/pdf",
                content.length,
                storedFilename,
                "FILE_UPLOADED",
                "Saved generated PDF " + originalFilename + ".");
    }

    public StoredFile createCompressedCopy(
            Long userId,
            Long fileId,
            int compressionLevel) {
        try {
            if (userId == null) {
                throw new IllegalArgumentException(
                        "Authenticated user is required.");
            }
            synchronized (storageQuotaService.lockForUser(userId)) {
                return self.createCompressedCopyWithinQuota(
                        userId,
                        fileId,
                        compressionLevel);
            }
        } catch (RuntimeException ex) {
            auditFile(
                    userId,
                    fileId,
                    null,
                    "FILE_COMPRESSED",
                    "Compressed copy creation failed. " + safeReason(ex),
                    AuditLogService.FAILURE);
            throw ex;
        }
    }

    @Transactional
    public StoredFile createCompressedCopyWithinQuota(
            Long userId,
            Long fileId,
            int compressionLevel) {
        StoredFile source = findOwnedFile(userId, fileId);
        if (isImageFile(source)) {
            throw new ResponseStatusException(
                    HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "Image files are excluded from compression.");
        }
        if (source.getFileSize() < MIN_ZIP_COMPRESS_BYTES) {
            throw new ResponseStatusException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "ZIP options are available for files of 50 MiB or larger.");
        }
        if (source.isCompressed()) {
            throw new ResponseStatusException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "This file is already a compressed copy.");
        }

        FileStorageService.CompressedFile compressed =
                fileStorageService.createCompressedCopy(
                        source.getStoredFilename(),
                        source.getOriginalFilename(),
                        compressionLevel);
        if (!compressed.reducedSize()) {
            throw new ResponseStatusException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "Compression would not reduce this file's size. No copy was created.");
        }

        try {
            storageQuotaService.enforceQuotaForUpload(
                    userId,
                    compressed.compressedSize());
        } catch (RuntimeException ex) {
            try {
                fileStorageService.deleteFile(compressed.storedFilename());
            } catch (RuntimeException cleanupException) {
                ex.addSuppressed(cleanupException);
            }
            throw ex;
        }

        String compressedFilename = compressedCopyFilename(
                source.getOriginalFilename());
        return persistStoredFile(
                userId,
                compressedFilename,
                "application/zip",
                compressed.compressedSize(),
                compressed.storedFilename(),
                "FILE_COMPRESSED",
                "Created compressed copy " + compressedFilename
                        + " from " + source.getOriginalFilename() + ".",
                true);
    }

    public StoredFile uploadFolderAsZip(
            Long userId,
            String folderName,
            List<MultipartFile> files,
            List<String> relativePaths,
            int compressionLevel) {
        try {
            validateFolderUpload(userId, folderName, files, relativePaths);
            synchronized (storageQuotaService.lockForUser(userId)) {
                return self.storeFolderArchiveWithinQuota(
                        userId,
                        folderName,
                        files,
                        relativePaths,
                        compressionLevel);
            }
        } catch (RuntimeException ex) {
            auditFile(
                    userId,
                    null,
                    folderName,
                    "FOLDER_UPLOADED",
                    "Folder upload failed. " + safeReason(ex),
                    AuditLogService.FAILURE);
            throw ex;
        }
    }

    @Transactional
    public StoredFile storeFolderArchiveWithinQuota(
            Long userId,
            String folderName,
            List<MultipartFile> files,
            List<String> relativePaths,
            int compressionLevel) {
        List<FileStorageService.FolderArchiveEntry> entries = new java.util.ArrayList<>();
        for (int index = 0; index < files.size(); index++) {
            entries.add(new FileStorageService.FolderArchiveEntry(
                    files.get(index),
                    relativePaths.get(index)));
        }

        FileStorageService.CompressedFile archive =
                fileStorageService.createFolderArchive(entries, compressionLevel);
        try {
            storageQuotaService.enforceQuotaForUpload(
                    userId,
                    archive.compressedSize());
        } catch (RuntimeException ex) {
            try {
                fileStorageService.deleteFile(archive.storedFilename());
            } catch (RuntimeException cleanupException) {
                ex.addSuppressed(cleanupException);
            }
            throw ex;
        }

        String archiveFilename = folderName + ".zip";
        return persistStoredFile(
                userId,
                archiveFilename,
                "application/zip",
                archive.compressedSize(),
                archive.storedFilename(),
                "FOLDER_UPLOADED",
                "Uploaded folder " + folderName + " as " + archiveFilename + ".",
                true);
    }

    @Transactional
    public StoredFile storeTextFileWithinQuota(
            Long userId,
            String originalFilename,
            String contentType,
            byte[] content) {
        storageQuotaService.enforceQuotaForUpload(userId, content.length);
        String storedFilename = fileStorageService.storeBytes(
                originalFilename,
                content);
        return persistStoredFile(
                userId,
                originalFilename,
                contentType,
                content.length,
                storedFilename);
    }

    private StoredFile persistStoredFile(
            Long userId,
            String originalFilename,
            String contentType,
            long fileSize,
            String storedFilename) {
        return persistStoredFile(
                userId,
                originalFilename,
                contentType,
                fileSize,
                storedFilename,
                "FILE_UPLOADED",
                "Uploaded file " + originalFilename + ".");
    }

    private StoredFile persistStoredFile(
            Long userId,
            String originalFilename,
            String contentType,
            long fileSize,
            String storedFilename,
            String auditAction,
            String auditDescription) {
        return persistStoredFile(
                userId,
                originalFilename,
                contentType,
                fileSize,
                storedFilename,
                auditAction,
                auditDescription,
                false);
    }

    private StoredFile persistStoredFile(
            Long userId,
            String originalFilename,
            String contentType,
            long fileSize,
            String storedFilename,
            String auditAction,
            String auditDescription,
            boolean compressed) {
        try {
            StoredFile storedFile = new StoredFile();
            storedFile.setUserId(userId);
            storedFile.setOriginalFilename(
                    Path.of(originalFilename).getFileName().toString());
            storedFile.setStoredFilename(storedFilename);
            storedFile.setContentType(contentType);
            storedFile.setFileSize(fileSize);
            storedFile.setCompressed(compressed);

            StoredFile saved = storedFileRepository.save(storedFile);
            auditFile(
                    userId,
                    saved.getId(),
                    saved.getOriginalFilename(),
                    auditAction,
                    auditDescription,
                    AuditLogService.SUCCESS);
            return saved;

        } catch (RuntimeException ex) {
            // Avoid leaving an orphaned file if metadata saving fails.
            try {
                fileStorageService.deleteFile(storedFilename);
            } catch (RuntimeException cleanupException) {
                ex.addSuppressed(cleanupException);
            }

            throw ex;
        }
    }

    private static boolean isImageFile(StoredFile storedFile) {
        String contentType = storedFile.getContentType();
        if (contentType != null
                && contentType.toLowerCase(Locale.ROOT).startsWith("image/")) {
            return true;
        }

        String filename = storedFile.getOriginalFilename();
        int extensionSeparator = filename == null ? -1 : filename.lastIndexOf('.');
        String extension = extensionSeparator < 0
                ? ""
                : filename.substring(extensionSeparator + 1)
                        .toLowerCase(Locale.ROOT);
        return IMAGE_EXTENSIONS.contains(extension);
    }

    private static void validateFolderUpload(
            Long userId,
            String folderName,
            List<MultipartFile> files,
            List<String> relativePaths) {
        if (userId == null) {
            throw new IllegalArgumentException(
                    "Authenticated user is required.");
        }
        if (folderName == null
                || folderName.isBlank()
                || folderName.length() > 245
                || folderName.equals(".")
                || folderName.equals("..")
                || folderName.contains("..")
                || folderName.matches(".*[<>:\"/\\\\|?*].*")) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "The selected folder has an invalid name.");
        }
        if (files == null
                || files.isEmpty()
                || relativePaths == null
                || files.size() != relativePaths.size()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Select a non-empty folder with valid file paths.");
        }

        long totalSize = 0L;
        for (int index = 0; index < files.size(); index++) {
            MultipartFile file = files.get(index);
            String relativePath = relativePaths.get(index);
            if (file == null
                    || relativePath == null
                    || !(relativePath.equals(folderName)
                            || relativePath.startsWith(folderName + "/"))) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "The selected folder contains an invalid file path.");
            }
            if (file.getSize() > MAX_FOLDER_UPLOAD_BYTES - totalSize) {
                throw new ResponseStatusException(
                        HttpStatus.CONTENT_TOO_LARGE,
                        "Folder uploads are limited to 1 GiB.");
            }
            totalSize += file.getSize();
        }
    }

    private static String compressedCopyFilename(String originalFilename) {
        String suffix = ".zip";
        int maxBaseLength = 255 - suffix.length();
        String baseName = originalFilename.length() <= maxBaseLength
                ? originalFilename
                : originalFilename.substring(0, maxBaseLength);
        return baseName + suffix;
    }

    @Transactional(readOnly = true)
    public List<StoredFile> getUserFiles(Long userId) {
        return storedFileRepository
                .findAllByUserIdOrderByUploadedAtDesc(userId);
    }

    @Transactional(readOnly = true)
    public StoredFile getUserFile(Long userId, Long fileId) {
        return storedFileRepository.findByIdAndUserId(fileId, userId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "File not found."));
    }

    @Transactional(readOnly = true)
    public FileContent readUserFileContent(Long userId, Long fileId) {
        try {
            StoredFile storedFile = findOwnedFile(userId, fileId);
            editableContentType(storedFile.getOriginalFilename());
            validateStoredTextContentType(storedFile);
            byte[] content = fileStorageService.readFileBytes(
                    storedFile.getStoredFilename(),
                    MAX_EDITOR_FILE_BYTES);
            validateUtf8(content);
            auditFile(
                    userId,
                    fileId,
                    storedFile.getOriginalFilename(),
                    "FILE_CONTENT_READ",
                    "Opened file content for " + storedFile.getOriginalFilename() + ".",
                    AuditLogService.SUCCESS);
            return new FileContent(content, contentEtag(content));
        } catch (RuntimeException ex) {
            auditFile(
                    userId,
                    fileId,
                    null,
                    "FILE_CONTENT_READ",
                    "File content read failed. " + safeReason(ex),
                    AuditLogService.FAILURE);
            throw ex;
        }
    }

    @Transactional
    public String updateTextFileContent(
            Long userId,
            Long fileId,
            String ifMatch,
            byte[] content) {
        try {
            if (content == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "File content is required.");
            }
            if (content.length > MAX_EDITOR_FILE_BYTES) {
                throw new ResponseStatusException(
                        HttpStatus.CONTENT_TOO_LARGE,
                        "Text files up to 5 MiB can be edited in the browser.");
            }

            validateUtf8(content);
            String expectedEtag = parseExpectedEtag(ifMatch);
            synchronized (storageQuotaService.lockForUser(userId)) {
                storageQuotaService.lockUserForFileMutation(userId);
                StoredFile storedFile = findOwnedFile(userId, fileId);
                String contentType = editableContentType(
                        storedFile.getOriginalFilename());
                validateStoredTextContentType(storedFile);
                byte[] currentContent = fileStorageService.readFileBytes(
                        storedFile.getStoredFilename(),
                        MAX_EDITOR_FILE_BYTES);
                validateUtf8(currentContent);
                String currentEtag = contentEtag(currentContent);

                if (!MessageDigest.isEqual(
                        currentEtag.getBytes(StandardCharsets.US_ASCII),
                        expectedEtag.getBytes(StandardCharsets.US_ASCII))) {
                    throw new ResponseStatusException(
                            HttpStatus.PRECONDITION_FAILED,
                            "This file changed after it was opened. Reload the latest version before saving.");
                }

                storageQuotaService.enforceQuotaForReplacement(
                        userId,
                        storedFile.getFileSize(),
                        content.length);

                FileStorageService.Replacement replacement =
                        fileStorageService.replaceFile(
                                storedFile.getStoredFilename(),
                                content);
                registerReplacementCompletion(replacement);
                storedFile.setFileSize((long) content.length);
                storedFile.setContentType(contentType);
                storedFile.setModifiedAt(LocalDateTime.now());
                storedFileRepository.save(storedFile);

                auditFile(
                        userId,
                        storedFile.getId(),
                        storedFile.getOriginalFilename(),
                        "FILE_CONTENT_UPDATED",
                        "Updated file " + storedFile.getOriginalFilename() + ".",
                        AuditLogService.SUCCESS);
                return contentEtag(content);
            }
        } catch (RuntimeException ex) {
            auditFile(
                    userId,
                    fileId,
                    null,
                    "FILE_CONTENT_UPDATED",
                    "File update failed. " + safeReason(ex),
                    AuditLogService.FAILURE);
            throw ex;
        }
    }

    @Transactional
    public void deleteUserFile(Long userId, Long fileId) {
        try {
            StoredFile storedFile = getUserFile(userId, fileId);

            // Delete the disk file first. If that fails, retain the metadata.
            fileStorageService.deleteFile(storedFile.getStoredFilename());
            storedFileRepository.delete(storedFile);
            auditFile(
                    userId,
                    storedFile.getId(),
                    storedFile.getOriginalFilename(),
                    "FILE_DELETED",
                    "Deleted file " + storedFile.getOriginalFilename() + ".",
                    AuditLogService.SUCCESS);
        } catch (RuntimeException ex) {
            auditFile(
                    userId,
                    fileId,
                    null,
                    "FILE_DELETED",
                    "File delete failed. " + safeReason(ex),
                    AuditLogService.FAILURE);
            throw ex;
        }
    }

    public Path getDownloadPath(Long userId, Long fileId) {
        StoredFile storedFile = getUserFile(userId, fileId);
        return fileStorageService.loadFile(
                storedFile.getStoredFilename());
    }

    public StoredFile openDownload(Long userId, Long fileId) {
        try {
            StoredFile storedFile = getUserFile(userId, fileId);
            fileStorageService.loadFile(storedFile.getStoredFilename());
            auditFile(
                    userId,
                    storedFile.getId(),
                    storedFile.getOriginalFilename(),
                    "FILE_DOWNLOADED",
                    "Downloaded file " + storedFile.getOriginalFilename() + ".",
                    AuditLogService.SUCCESS);
            return storedFile;
        } catch (RuntimeException ex) {
            auditFile(
                    userId,
                    fileId,
                    null,
                    "FILE_DOWNLOADED",
                    "File download failed. " + safeReason(ex),
                    AuditLogService.FAILURE);
            throw ex;
        }
    }

    private void auditFile(
            Long userId,
            Long fileId,
            String filename,
            String action,
            String description,
            String outcome) {
        AppUser actor = findUser(userId);
        String detail = filename == null || filename.isBlank()
                ? description
                : description;
        auditLogService.record(
                actor == null ? userId : actor.getId(),
                actor == null ? null : actor.getUsername(),
                actor == null ? null : actor.getUniqueUserId(),
                action,
                "FILE",
                fileId,
                null,
                detail,
                outcome);
    }

    private StoredFile findOwnedFile(Long userId, Long fileId) {
        return storedFileRepository.findByIdAndUserId(fileId, userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "File not found."));
    }

    private static String editableContentType(String filename) {
        int extensionSeparator = filename == null ? -1 : filename.lastIndexOf('.');
        String extension = extensionSeparator < 0
                ? ""
                : filename.substring(extensionSeparator + 1)
                        .toLowerCase(Locale.ROOT);
        String contentType = EDITABLE_CONTENT_TYPES.get(extension);
        if (contentType == null) {
            throw new ResponseStatusException(
                    HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "This file format is not supported for text editing.");
        }
        return contentType;
    }

    private static void validateStoredTextContentType(StoredFile storedFile) {
        String contentType = storedFile.getContentType();
        String mediaType = contentType == null
                ? ""
                : contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);

        if (mediaType.isBlank()
                || "application/octet-stream".equals(mediaType)
                || "binary/octet-stream".equals(mediaType)
                || mediaType.startsWith("text/")) {
            return;
        }

        String expectedType = editableContentType(
                storedFile.getOriginalFilename()).split(";", 2)[0];
        String extension = storedFile.getOriginalFilename()
                .substring(storedFile.getOriginalFilename().lastIndexOf('.') + 1)
                .toLowerCase(Locale.ROOT);
        boolean compatibleApplicationType = switch (extension) {
            case "json" -> "application/json".equals(mediaType);
            case "xml" -> "application/xml".equals(mediaType);
            case "js", "jsx" -> "application/javascript".equals(mediaType);
            case "sql" -> "application/sql".equals(mediaType);
            case "yaml", "yml" -> "application/yaml".equals(mediaType)
                    || "application/x-yaml".equals(mediaType);
            default -> false;
        };

        if (!expectedType.equals(mediaType) && !compatibleApplicationType) {
            throw new ResponseStatusException(
                    HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "The stored MIME type does not match a supported text format.");
        }
    }

    private static void validateUtf8(byte[] content) {
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content));
        } catch (CharacterCodingException ex) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "The editor only accepts valid UTF-8 text.",
                    ex);
        }
    }

    private static String parseExpectedEtag(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.PRECONDITION_REQUIRED,
                    "A file version is required to save changes.");
        }

        String etag = ifMatch.trim();
        if (etag.startsWith("W/") || etag.equals("*")) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "A strong file version is required to save changes.");
        }
        if (etag.startsWith("\"") && etag.endsWith("\"") && etag.length() > 2) {
            etag = etag.substring(1, etag.length() - 1);
        }
        if (!etag.matches("[0-9a-f]{64}")) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "The file version is invalid.");
        }
        return etag;
    }

    private static String contentEtag(byte[] content) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(
                    "SHA-256 is unavailable.", ex);
        }
    }

    private void registerReplacementCompletion(
            FileStorageService.Replacement replacement) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            fileStorageService.commitReplacement(replacement);
            return;
        }

        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        try {
                            if (status == STATUS_COMMITTED) {
                                fileStorageService.commitReplacement(replacement);
                            } else {
                                fileStorageService.rollbackReplacement(replacement);
                            }
                        } catch (RuntimeException ex) {
                            logger.error(
                                    "Could not complete stored-file replacement cleanup",
                                    ex);
                        }
                    }
                });
    }

    private AppUser findUser(Long userId) {
        if (userId == null || userRepository == null) {
            return null;
        }

        Optional<AppUser> user = userRepository.findById(userId);
        if (user == null || user.isEmpty()) {
            return null;
        }

        return user.get();
    }

    private static String fileName(String originalFilename) {
        if (originalFilename == null || originalFilename.isBlank()) {
            return null;
        }

        return Path.of(originalFilename).getFileName().toString();
    }

    private static String safeReason(RuntimeException ex) {
        String message = ex.getMessage();
        if (message == null || message.isBlank()) {
            return "The operation could not be completed.";
        }

        return message.length() <= 300 ? message : message.substring(0, 300);
    }

    public record FileContent(byte[] bytes, String etag) {
    }
}