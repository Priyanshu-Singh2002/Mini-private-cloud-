package com.minicloud.service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.UUID;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

@Service
public class FileStorageService {

    /** Compression levels exposed by the upload API. */
    public enum CompressionLevel {
        NONE, FAST, BALANCED, MAX
    }

    /** Result of storing one uploaded file, including on-disk (compressed) size. */
    public record StorageResult(
            String storedFilename,
            long sizeOnDisk,
            long originalSize,
            boolean compressed,
            String compressionLevel
    ) {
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

    /**
     * Stores the uploaded file, applying lossless {@link Deflater} compression
     * when the file is not an image and not already in a compressed format.
     * Images (image/*) and formats such as .zip/.gz/.7z/.rar are stored as-is.
     */
    public StorageResult storeFile(
            MultipartFile file,
            String compressionLevel,
            String contentType,
            String originalFilename) {

        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException(
                    "Please select a non-empty file.");
        }

        String cleanFilename = StringUtils.cleanPath(
                originalFilename == null ? "" : originalFilename);

        if (cleanFilename.isBlank()
                || cleanFilename.contains("..")
                || cleanFilename.contains("/")
                || cleanFilename.contains("\\")) {
            throw new IllegalArgumentException(
                    "Invalid filename.");
        }

        String storedFilename = UUID.randomUUID().toString();

        String level = normalizeCompressionLevel(compressionLevel);
        boolean compressible = isCompressible(contentType, cleanFilename)
                && !CompressionLevel.NONE.name().equalsIgnoreCase(level);
        int deflaterLevel = toDeflaterLevel(level);

        Path destination;
        try {
            initializeStorage();

            destination = storageDirectory
                    .resolve(storedFilename)
                    .normalize();

            if (!destination.startsWith(storageDirectory)) {
                throw new IllegalArgumentException(
                        "Invalid storage path.");
            }

            long originalSize = file.getSize();
            boolean compressed;

            try (InputStream inputStream = file.getInputStream()) {
                if (compressible) {
                    try (OutputStream out = Files.newOutputStream(destination);
                         DeflaterOutputStream deflater =
                             new DeflaterOutputStream(
                                 out, new Deflater(deflaterLevel))) {
                        inputStream.transferTo(deflater);
                    }
                    compressed = true;
                } else {
                    Files.copy(
                            inputStream,
                            destination,
                            StandardCopyOption.REPLACE_EXISTING);
                    compressed = false;
                }
            }

            long sizeOnDisk = Files.size(destination);
            String storedLevel = compressed ? level : null;

            return new StorageResult(
                    storedFilename,
                    sizeOnDisk,
                    originalSize,
                    compressed,
                    storedLevel);

        } catch (IOException ex) {
            throw new IllegalStateException(
                    "Could not store the uploaded file.", ex);
        }
    }

    private boolean isCompressible(String contentType, String originalFilename) {
        if (contentType != null && contentType.startsWith("image/")) {
            return false;
        }
        if (originalFilename != null) {
            String name = originalFilename.toLowerCase(Locale.ROOT);
            if (name.endsWith(".zip")
                    || name.endsWith(".gz")
                    || name.endsWith(".7z")
                    || name.endsWith(".rar")) {
                return false;
            }
        }
        return true;
    }

    private String normalizeCompressionLevel(String compressionLevel) {
        if (compressionLevel == null || compressionLevel.isBlank()) {
            return CompressionLevel.BALANCED.name();
        }
        for (CompressionLevel value : CompressionLevel.values()) {
            if (value.name().equalsIgnoreCase(compressionLevel)) {
                return value.name();
            }
        }
        return CompressionLevel.BALANCED.name();
    }

    private int toDeflaterLevel(String level) {
        return switch (level) {
            case "FAST" -> Deflater.BEST_SPEED;
            case "MAX" -> Deflater.BEST_COMPRESSION;
            case "NONE" -> Deflater.NO_COMPRESSION;
            default -> Deflater.DEFAULT_COMPRESSION;
        };
    }

    public Path loadFile(String storedFilename) {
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

        if (!Files.isRegularFile(filePath)) {
            throw new IllegalArgumentException(
                    "File not found on disk.");
        }

        return filePath;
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
        try {
            Files.deleteIfExists(loadFile(storedFilename));
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "Could not delete the stored file.", ex);
        }
    }
}