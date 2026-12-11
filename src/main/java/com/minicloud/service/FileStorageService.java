package com.minicloud.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Service
public class FileStorageService {

    private static final Set<String> IMAGE_EXTENSIONS = Set.of(
            "3fr", "arw", "avif", "bmp", "cr2", "cr3", "dng", "erf",
            "gif", "heic", "heif", "ico", "jfif", "jpeg", "jpg", "kdc",
            "mos", "mrw", "nef", "nrw", "orf", "pef", "png", "raf",
            "raw", "rw2", "srw", "svg", "tif", "tiff", "webp");

    public record Replacement(Path originalPath, Path backupPath) {
    }

    public record CompressedFile(
            String storedFilename,
            long originalSize,
            long compressedSize) {

        public boolean reducedSize() {
            return storedFilename != null;
        }
    }

    public record FolderArchiveEntry(MultipartFile file, String relativePath) {
    }

    private final Path storageDirectory;

    public FileStorageService(
            @Value("${app.storage.location:storage}") String storageLocation) {

        this.storageDirectory = Paths.get(storageLocation)
                .toAbsolutePath()
                .normalize();
    }

    public void initializeStorage() {
        try {
            Files.createDirectories(storageDirectory);
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "Could not initialize file storage.", ex);
        }
    }

    public String storeFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException(
                    "Please select a non-empty file.");
        }

        String originalFilename = StringUtils.cleanPath(
                file.getOriginalFilename() == null
                        ? ""
                        : file.getOriginalFilename());

        if (originalFilename.isBlank()
                || originalFilename.contains("..")
                || originalFilename.contains("/")
                || originalFilename.contains("\\")) {
            throw new IllegalArgumentException(
                    "Invalid filename.");
        }

        String storedFilename = UUID.randomUUID().toString();

        try {
            initializeStorage();

            Path destination = storageDirectory
                    .resolve(storedFilename)
                    .normalize();

            if (!destination.startsWith(storageDirectory)) {
                throw new IllegalArgumentException(
                        "Invalid storage path.");
            }

            try (InputStream inputStream = file.getInputStream()) {
                Files.copy(
                        inputStream,
                        destination,
                        StandardCopyOption.REPLACE_EXISTING);
            }

            return storedFilename;

        } catch (IOException ex) {
            throw new IllegalStateException(
                    "Could not store the uploaded file.", ex);
        }
    }

    public String storeBytes(String originalFilename, byte[] content) {
        validateOriginalFilename(originalFilename);
        if (content == null) {
            throw new IllegalArgumentException("File content is required.");
        }

        String storedFilename = UUID.randomUUID().toString();
        try {
            initializeStorage();
            Path destination = storageDirectory
                    .resolve(storedFilename)
                    .normalize();

            if (!destination.startsWith(storageDirectory)) {
                throw new IllegalArgumentException("Invalid storage path.");
            }

            Files.write(destination, content);
            return storedFilename;
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "Could not store the uploaded file.", ex);
        }
    }

    public Path loadFile(String storedFilename) {
        Path filePath = resolveStoredFilePath(storedFilename);

        if (!Files.isRegularFile(filePath)) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "The stored file is missing. Upload it again before opening it.");
        }

        return filePath;
    }

    private Path resolveStoredFilePath(String storedFilename) {
        if (storedFilename == null
                || !storedFilename.matches(
                        "[0-9a-fA-F-]{36}")) {
            throw new IllegalArgumentException(
                    "Invalid stored filename.");
        }

        Path filePath = storageDirectory
                .resolve(storedFilename)
                .normalize();

        if (!filePath.startsWith(storageDirectory)) {
            throw new IllegalArgumentException(
                    "Invalid storage path.");
        }

        return filePath;
    }

    public byte[] readFileBytes(String storedFilename, long maxBytes) {
        return readBoundedBytes(
                storedFilename,
                maxBytes,
                "Text files up to 5 MiB can be opened in the editor.");
    }

    public byte[] readBoundedBytes(String storedFilename, long maxBytes) {
        return readBoundedBytes(
                storedFilename,
                maxBytes,
                "The stored file exceeds the processing size limit.");
    }

    private byte[] readBoundedBytes(
            String storedFilename,
            long maxBytes,
            String tooLargeMessage) {
        Path filePath = loadFile(storedFilename);

        try {
            long size = Files.size(filePath);
            if (size > maxBytes) {
                throw new ResponseStatusException(
                        HttpStatus.CONTENT_TOO_LARGE,
                        tooLargeMessage);
            }

            return Files.readAllBytes(filePath);
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "Could not read the stored file.", ex);
        }
    }

    public CompressedFile createCompressedCopy(
            String storedFilename,
            String archiveEntryName,
            int compressionLevel) {
        validateCompressionLevel(compressionLevel);
        validateArchiveEntryName(archiveEntryName);
        Path sourcePath = loadFile(storedFilename);
        Path temporaryPath = null;
        long originalSize;
        try {
            initializeStorage();
            originalSize = Files.size(sourcePath);
            temporaryPath = Files.createTempFile(
                    storageDirectory, "compress-", ".tmp");
            try (ZipOutputStream output = new ZipOutputStream(
                    Files.newOutputStream(
                            temporaryPath,
                            StandardOpenOption.WRITE,
                            StandardOpenOption.TRUNCATE_EXISTING))) {
                output.setLevel(compressionLevel);
                output.putNextEntry(new ZipEntry(archiveEntryName));
                Files.copy(sourcePath, output);
                output.closeEntry();
            }

            long compressedSize = Files.size(temporaryPath);
            if (compressedSize >= originalSize) {
                Files.deleteIfExists(temporaryPath);
                return new CompressedFile(null, originalSize, compressedSize);
            }

            String compressedStoredFilename = UUID.randomUUID().toString();
            Path destinationPath = storageDirectory
                    .resolve(compressedStoredFilename)
                    .normalize();
            if (!destinationPath.startsWith(storageDirectory)) {
                throw new IllegalArgumentException("Invalid storage path.");
            }

            try {
                Files.move(
                        temporaryPath,
                        destinationPath,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temporaryPath, destinationPath);
            }
            return new CompressedFile(
                    compressedStoredFilename,
                    originalSize,
                    compressedSize);
        } catch (IOException ex) {
            deleteAfterFailedReplacement(temporaryPath, ex);
            throw new IllegalStateException(
                    "Could not create a compressed copy of the stored file.",
                    ex);
        }
    }

    public CompressedFile createFolderArchive(
            List<FolderArchiveEntry> entries,
            int compressionLevel) {
        validateCompressionLevel(compressionLevel);
        if (entries == null || entries.isEmpty()) {
            throw new IllegalArgumentException("Select a non-empty folder.");
        }

        List<ValidatedFolderEntry> validatedEntries = new ArrayList<>();
        Set<String> seenPaths = new HashSet<>();
        long originalSize = 0L;
        for (FolderArchiveEntry entry : entries) {
            if (entry == null || entry.file() == null) {
                throw new IllegalArgumentException(
                        "The selected folder contains an invalid file.");
            }
            String relativePath = validateFolderEntryPath(entry.relativePath());
            if (!seenPaths.add(relativePath)) {
                throw new IllegalArgumentException(
                        "The selected folder contains duplicate file paths.");
            }
            if (entry.file().getSize() > Long.MAX_VALUE - originalSize) {
                throw new IllegalArgumentException(
                        "The selected folder is too large to upload.");
            }
            originalSize += entry.file().getSize();
            validatedEntries.add(new ValidatedFolderEntry(
                    entry.file(),
                    relativePath,
                    isImageFile(relativePath, entry.file().getContentType())));
        }

        Path temporaryPath = null;
        try {
            initializeStorage();
            temporaryPath = Files.createTempFile(
                    storageDirectory, "folder-", ".tmp");
            try (ZipOutputStream output = new ZipOutputStream(
                    Files.newOutputStream(
                            temporaryPath,
                            StandardOpenOption.WRITE,
                            StandardOpenOption.TRUNCATE_EXISTING))) {
                output.setLevel(compressionLevel);
                for (ValidatedFolderEntry entry : validatedEntries) {
                    if (entry.image()) {
                        writeStoredEntry(output, entry);
                    } else {
                        output.putNextEntry(new ZipEntry(entry.relativePath()));
                        try (InputStream input = entry.file().getInputStream()) {
                            input.transferTo(output);
                        }
                        output.closeEntry();
                    }
                }
            }

            long compressedSize = Files.size(temporaryPath);
            String compressedStoredFilename = UUID.randomUUID().toString();
            Path destinationPath = storageDirectory
                    .resolve(compressedStoredFilename)
                    .normalize();
            if (!destinationPath.startsWith(storageDirectory)) {
                throw new IllegalArgumentException("Invalid storage path.");
            }
            try {
                Files.move(
                        temporaryPath,
                        destinationPath,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temporaryPath, destinationPath);
            }

            return new CompressedFile(
                    compressedStoredFilename,
                    originalSize,
                    compressedSize);
        } catch (IOException ex) {
            deleteAfterFailedReplacement(temporaryPath, ex);
            throw new IllegalStateException(
                    "Could not create an archive from the selected folder.",
                    ex);
        }
    }

    public Replacement replaceFile(String storedFilename, byte[] content) {
        Path originalPath = loadFile(storedFilename);
        Path temporaryPath = null;
        Path backupPath = null;

        try {
            temporaryPath = Files.createTempFile(
                    storageDirectory, "editor-", ".tmp");
            backupPath = Files.createTempFile(
                    storageDirectory, "editor-", ".bak");
            Files.write(
                    temporaryPath,
                    content,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING);
            Files.copy(
                    originalPath,
                    backupPath,
                    StandardCopyOption.REPLACE_EXISTING);

            try {
                Files.move(
                        temporaryPath,
                        originalPath,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(
                        temporaryPath,
                        originalPath,
                        StandardCopyOption.REPLACE_EXISTING);
            }

            return new Replacement(originalPath, backupPath);
        } catch (IOException ex) {
            restoreAfterFailedReplacement(originalPath, backupPath, ex);
            deleteAfterFailedReplacement(temporaryPath, ex);
            throw new IllegalStateException(
                    "Could not safely update the stored file.", ex);
        }
    }

    public void commitReplacement(Replacement replacement) {
        try {
            Files.deleteIfExists(replacement.backupPath());
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "Could not clean up the stored file backup.", ex);
        }
    }

    public void rollbackReplacement(Replacement replacement) {
        try {
            try {
                Files.move(
                        replacement.backupPath(),
                        replacement.originalPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(
                        replacement.backupPath(),
                        replacement.originalPath(),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "Could not restore the original stored file.", ex);
        }
    }

    public String readBoundedText(String storedFilename, long maxBytes) {
        Path filePath = loadFile(storedFilename);

        try {
            long size = Files.size(filePath);
            if (size > maxBytes) {
                throw new IllegalArgumentException(
                        "Input file exceeds the job processing size limit.");
            }

            byte[] bytes = Files.readAllBytes(filePath);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "Could not read the stored file.", ex);
        }
    }

    public void deleteFile(String storedFilename) {
        Path filePath = resolveStoredFilePath(storedFilename);
        try {
            if (Files.exists(filePath) && !Files.isRegularFile(filePath)) {
                throw new IllegalStateException(
                        "Stored path is not a regular file.");
            }
            Files.deleteIfExists(filePath);
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "Could not delete the stored file.", ex);
        }
    }

    private static void restoreAfterFailedReplacement(
            Path originalPath,
            Path backupPath,
            IOException failure) {
        if (backupPath == null || !Files.exists(backupPath)) {
            return;
        }

        try {
            Files.copy(
                    backupPath,
                    originalPath,
                    StandardCopyOption.REPLACE_EXISTING);
            Files.deleteIfExists(backupPath);
        } catch (IOException restoreFailure) {
            failure.addSuppressed(restoreFailure);
        }
    }

    private static void deleteAfterFailedReplacement(
            Path path,
            IOException failure) {
        if (path == null) {
            return;
        }

        try {
            Files.deleteIfExists(path);
        } catch (IOException cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
        }
    }

    private static void validateOriginalFilename(String originalFilename) {
        String cleanedFilename = StringUtils.cleanPath(
                originalFilename == null ? "" : originalFilename);
        if (cleanedFilename.isBlank()
                || cleanedFilename.contains("..")
                || cleanedFilename.contains("/")
                || cleanedFilename.contains("\\")) {
            throw new IllegalArgumentException("Invalid filename.");
        }
    }

    private static void validateCompressionLevel(int compressionLevel) {
        if (compressionLevel < Deflater.BEST_SPEED
                || compressionLevel > Deflater.BEST_COMPRESSION) {
            throw new IllegalArgumentException(
                    "Choose a ZIP compression level from 1 to 9.");
        }
    }

    private static void validateArchiveEntryName(String archiveEntryName) {
        if (archiveEntryName == null
                || archiveEntryName.isBlank()
                || archiveEntryName.equals(".")
                || archiveEntryName.equals("..")
                || archiveEntryName.contains("..")
                || archiveEntryName.contains("/")
                || archiveEntryName.contains("\\")) {
            throw new IllegalArgumentException("Invalid archive entry name.");
        }
    }

    private static String validateFolderEntryPath(String relativePath) {
        if (relativePath == null
                || relativePath.isBlank()
                || relativePath.startsWith("/")
                || relativePath.contains("\\")
                || relativePath.contains(":")) {
            throw new IllegalArgumentException(
                    "The selected folder contains an invalid path.");
        }
        String[] segments = relativePath.split("/", -1);
        for (String segment : segments) {
            if (segment.isBlank() || segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException(
                        "The selected folder contains an invalid path.");
            }
        }
        return String.join("/", segments);
    }

    private static boolean isImageFile(String filename, String contentType) {
        if (contentType != null
                && contentType.toLowerCase(java.util.Locale.ROOT).startsWith("image/")) {
            return true;
        }
        int separator = filename.lastIndexOf('.');
        String extension = separator < 0
                ? ""
                : filename.substring(separator + 1)
                        .toLowerCase(Locale.ROOT);
        return IMAGE_EXTENSIONS.contains(extension);
    }

    private static void writeStoredEntry(
            ZipOutputStream output,
            ValidatedFolderEntry entry) throws IOException {
        CRC32 crc = new CRC32();
        try (InputStream input = entry.file().getInputStream()) {
            byte[] buffer = new byte[8192];
            int bytesRead;
            while ((bytesRead = input.read(buffer)) != -1) {
                crc.update(buffer, 0, bytesRead);
            }
        }

        ZipEntry zipEntry = new ZipEntry(entry.relativePath());
        zipEntry.setMethod(ZipEntry.STORED);
        zipEntry.setSize(entry.file().getSize());
        zipEntry.setCompressedSize(entry.file().getSize());
        zipEntry.setCrc(crc.getValue());
        output.putNextEntry(zipEntry);
        try (InputStream input = entry.file().getInputStream()) {
            input.transferTo(output);
        }
        output.closeEntry();
    }

    private record ValidatedFolderEntry(
            MultipartFile file,
            String relativePath,
            boolean image) {
    }
}