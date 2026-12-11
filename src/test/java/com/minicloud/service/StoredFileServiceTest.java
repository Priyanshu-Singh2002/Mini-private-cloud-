package com.minicloud.service;

import com.minicloud.entity.StoredFile;
import com.minicloud.entity.AppUser;
import com.minicloud.repository.StoredFileRepository;
import com.minicloud.repository.AppUserRepository;
import com.minicloud.service.AuditLogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.nio.file.Files;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipFile;
import java.util.zip.ZipEntry;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class StoredFileServiceTest {

        @Mock
        private StoredFileRepository storedFileRepository;

        @Mock
        private FileStorageService fileStorageService;

        @Mock
        private StorageQuotaService storageQuotaService;

        @Mock
        private AppUserRepository userRepository;

        @Mock
        private AuditLogService auditLogService;

        private StoredFileService storedFileService;

        private StoredFile file;

        @BeforeEach
        void setUp() {
                storedFileService = new StoredFileService(
                                storedFileRepository,
                                fileStorageService,
                                storageQuotaService,
                                userRepository,
                                auditLogService,
                                null);

                file = new StoredFile();
                file.setUserId(2L);
                file.setOriginalFilename("test.txt");
                file.setStoredFilename(
                                "579df9d0-7993-44b2-bf69-18a7a31ceed6");
                file.setContentType("text/plain");
                file.setFileSize(37L);
        }

        @Test
        void userCanAccessOwnFile() {
                when(storedFileRepository.findByIdAndUserId(1L, 2L))
                                .thenReturn(Optional.of(file));

                StoredFile result = storedFileService.getUserFile(2L, 1L);

                assertEquals("test.txt", result.getOriginalFilename());
                verify(storedFileRepository).findByIdAndUserId(1L, 2L);
        }

        @Test
        void userCannotAccessAnotherUsersFile() {
                when(storedFileRepository.findByIdAndUserId(1L, 3L))
                                .thenReturn(Optional.empty());

                assertThrows(
                                IllegalArgumentException.class,
                                () -> storedFileService.getUserFile(3L, 1L));

                verify(fileStorageService, never()).loadFile(anyString());
        }

        @Test
        void userCannotDownloadAnotherUsersFile() {
                when(storedFileRepository.findByIdAndUserId(1L, 3L))
                                .thenReturn(Optional.empty());

                assertThrows(
                                IllegalArgumentException.class,
                                () -> storedFileService.getDownloadPath(3L, 1L));

                verify(fileStorageService, never()).loadFile(anyString());
        }

        @Test
        void generatedPdfIsStoredForOwnerAndCountsAgainstQuota() {
                when(storageQuotaService.lockForUser(2L))
                                .thenReturn(new Object());
                when(fileStorageService.storeBytes(
                                "generated.pdf",
                                new byte[] {1, 2, 3}))
                                .thenReturn("579df9d0-7993-44b2-bf69-18a7a31ceed6");
                when(storedFileRepository.save(any(StoredFile.class)))
                                .thenAnswer(invocation -> invocation.getArgument(0));
                when(userRepository.findById(2L))
                                .thenReturn(Optional.empty());

                StoredFile saved = storedFileService.saveGeneratedPdf(
                                2L,
                                "generated.pdf",
                                new byte[] {1, 2, 3});

                assertEquals(2L, saved.getUserId());
                assertEquals("generated.pdf", saved.getOriginalFilename());
                assertEquals("application/pdf", saved.getContentType());
                assertEquals(3L, saved.getFileSize());
                verify(storageQuotaService).enforceQuotaForUpload(2L, 3L);
        }

        @Test
        void generatedPdfQuotaFailureDoesNotWriteFile() {
                when(storageQuotaService.lockForUser(2L))
                                .thenReturn(new Object());
                doThrow(new ResponseStatusException(
                                HttpStatus.CONTENT_TOO_LARGE,
                                "Quota exceeded."))
                                .when(storageQuotaService)
                                .enforceQuotaForUpload(2L, 3L);

                assertThrows(
                                ResponseStatusException.class,
                                () -> storedFileService.saveGeneratedPdf(
                                                2L,
                                                "generated.pdf",
                                                new byte[] {1, 2, 3}));

                verify(fileStorageService, never()).storeBytes(anyString(), any());
        }

        @Test
        void saveUpdatesOnlyOwnedUtf8TextAndReturnsNewVersion() throws Exception {
                byte[] original = "before".getBytes(StandardCharsets.UTF_8);
                byte[] updated = "after".getBytes(StandardCharsets.UTF_8);
                file.setFileSize((long) original.length);
                when(storageQuotaService.lockForUser(2L)).thenReturn(new Object());
                when(storedFileRepository.findByIdAndUserId(1L, 2L))
                                .thenReturn(Optional.of(file));
                when(fileStorageService.readFileBytes(
                                file.getStoredFilename(),
                                StoredFileService.MAX_EDITOR_FILE_BYTES))
                                .thenReturn(original);
                when(fileStorageService.replaceFile(
                                file.getStoredFilename(),
                                updated))
                                .thenReturn(new FileStorageService.Replacement(
                                                Path.of("stored"), Path.of("backup")));

                String updatedEtag = storedFileService.updateTextFileContent(
                                2L, 1L, "\"" + etag(original) + "\"", updated);

                assertEquals(etag(updated), updatedEtag);
                assertEquals((long) updated.length, file.getFileSize());
                assertEquals("text/plain;charset=UTF-8", file.getContentType());
                verify(storageQuotaService).lockUserForFileMutation(2L);
                verify(storageQuotaService).enforceQuotaForReplacement(
                                2L, original.length, updated.length);
                verify(storedFileRepository).save(file);
                verify(fileStorageService).commitReplacement(any());
        }

        @Test
        void readingReturnsVersionForSupportedTextOnly() throws Exception {
                byte[] content = "private text".getBytes(StandardCharsets.UTF_8);
                when(storedFileRepository.findByIdAndUserId(1L, 2L))
                                .thenReturn(Optional.of(file));
                when(fileStorageService.readFileBytes(
                                file.getStoredFilename(),
                                StoredFileService.MAX_EDITOR_FILE_BYTES))
                                .thenReturn(content);

                StoredFileService.FileContent result =
                                storedFileService.readUserFileContent(2L, 1L);

                assertArrayEquals(content, result.bytes());
                assertEquals(etag(content), result.etag());
                verify(fileStorageService).readFileBytes(
                                file.getStoredFilename(),
                                StoredFileService.MAX_EDITOR_FILE_BYTES);
        }

        @Test
        void readingRejectsNonTextExtensions() {
                file.setOriginalFilename("manual.pdf");
                file.setContentType("application/pdf");
                when(storedFileRepository.findByIdAndUserId(1L, 2L))
                                .thenReturn(Optional.of(file));

                ResponseStatusException exception = assertThrows(
                                ResponseStatusException.class,
                                () -> storedFileService.readUserFileContent(2L, 1L));

                assertEquals(
                                HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                                exception.getStatusCode());
                verify(fileStorageService, never()).readFileBytes(anyString(), anyLong());
        }

        @Test
        void saveRejectsFilesWithNonTextMimeTypes() {
                file.setContentType("application/pdf");
                when(storageQuotaService.lockForUser(2L)).thenReturn(new Object());
                when(storedFileRepository.findByIdAndUserId(1L, 2L))
                                .thenReturn(Optional.of(file));

                ResponseStatusException exception = assertThrows(
                                ResponseStatusException.class,
                                () -> storedFileService.updateTextFileContent(
                                                2L,
                                                1L,
                                                "\"" + "0".repeat(64) + "\"",
                                                "replacement".getBytes(StandardCharsets.UTF_8)));

                assertEquals(
                                HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                                exception.getStatusCode());
                verify(fileStorageService, never()).replaceFile(anyString(), any());
        }

        @Test
        void saveAsCreatesNewOwnedTextFileThroughQuotaAndStorage() {
                byte[] content = "new file".getBytes(StandardCharsets.UTF_8);
                when(storageQuotaService.lockForUser(2L)).thenReturn(new Object());
                when(fileStorageService.storeBytes("copy.txt", content))
                                .thenReturn("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
                when(storedFileRepository.save(any(StoredFile.class)))
                                .thenAnswer(invocation -> invocation.getArgument(0));

                StoredFile saved = storedFileService.saveTextFile(
                                2L,
                                "copy.txt",
                                content);

                assertEquals(2L, saved.getUserId());
                assertEquals("copy.txt", saved.getOriginalFilename());
                assertEquals((long) content.length, saved.getFileSize());
                verify(storageQuotaService).enforceQuotaForUpload(2L, content.length);
                verify(fileStorageService).storeBytes("copy.txt", content);
        }

        @Test
        void compressedCopyUsesQuotaAndKeepsOriginalFile() {
                file.setFileSize(StoredFileService.MIN_ZIP_COMPRESS_BYTES);
                when(storageQuotaService.lockForUser(2L)).thenReturn(new Object());
                when(storedFileRepository.findByIdAndUserId(1L, 2L))
                                .thenReturn(Optional.of(file));
                when(fileStorageService.createCompressedCopy(
                                file.getStoredFilename(),
                                file.getOriginalFilename(),
                                9))
                                .thenReturn(new FileStorageService.CompressedFile(
                                                "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                                                1000L,
                                                200L));
                when(storedFileRepository.save(any(StoredFile.class)))
                                .thenAnswer(invocation -> invocation.getArgument(0));

                StoredFile compressed = storedFileService.createCompressedCopy(2L, 1L, 9);

                assertEquals("test.txt.zip", compressed.getOriginalFilename());
                assertEquals("application/zip", compressed.getContentType());
                assertEquals(200L, compressed.getFileSize());
                assertTrue(compressed.isCompressed());
                assertFalse(file.isCompressed());
                assertNotEquals(file.getStoredFilename(), compressed.getStoredFilename());
                verify(storageQuotaService).enforceQuotaForUpload(2L, 200L);
                verify(fileStorageService).createCompressedCopy(
                                file.getStoredFilename(),
                                file.getOriginalFilename(),
                                9);
        }

        @Test
        void compressedCopyRejectsImages() {
                file.setOriginalFilename("photo.png");
                file.setContentType("image/png");
                when(storageQuotaService.lockForUser(2L)).thenReturn(new Object());
                when(storedFileRepository.findByIdAndUserId(1L, 2L))
                                .thenReturn(Optional.of(file));

                ResponseStatusException exception = assertThrows(
                                ResponseStatusException.class,
                                () -> storedFileService.createCompressedCopy(2L, 1L, 6));

                assertEquals(
                                HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                                exception.getStatusCode());
                verify(fileStorageService, never()).createCompressedCopy(
                                anyString(),
                                anyString(),
                                anyInt());
        }

        @Test
        void compressedCopyIsNotCreatedWhenSizeDoesNotDecrease() {
                file.setFileSize(StoredFileService.MIN_ZIP_COMPRESS_BYTES);
                when(storageQuotaService.lockForUser(2L)).thenReturn(new Object());
                when(storedFileRepository.findByIdAndUserId(1L, 2L))
                                .thenReturn(Optional.of(file));
                when(fileStorageService.createCompressedCopy(
                                file.getStoredFilename(),
                                file.getOriginalFilename(),
                                6))
                                .thenReturn(new FileStorageService.CompressedFile(
                                                null,
                                                1000L,
                                                1100L));

                ResponseStatusException exception = assertThrows(
                                ResponseStatusException.class,
                                () -> storedFileService.createCompressedCopy(2L, 1L, 6));

                assertEquals(
                                HttpStatus.UNPROCESSABLE_ENTITY,
                                exception.getStatusCode());
                verify(storageQuotaService, never())
                                .enforceQuotaForUpload(anyLong(), anyLong());
                verify(storedFileRepository, never()).save(any(StoredFile.class));
        }

        @Test
        void compressedCopyOptionsAreHiddenForFilesBelowThreshold() {
                when(storageQuotaService.lockForUser(2L)).thenReturn(new Object());
                when(storedFileRepository.findByIdAndUserId(1L, 2L))
                                .thenReturn(Optional.of(file));

                ResponseStatusException exception = assertThrows(
                                ResponseStatusException.class,
                                () -> storedFileService.createCompressedCopy(2L, 1L, 6));

                assertEquals(
                                HttpStatus.UNPROCESSABLE_ENTITY,
                                exception.getStatusCode());
                verify(fileStorageService, never()).createCompressedCopy(
                                anyString(),
                                anyString(),
                                anyInt());
        }

        @Test
        void folderUploadCreatesOneQuotaCountedZipFile() {
                MockMultipartFile html = new MockMultipartFile(
                                "files",
                                "index.html",
                                "text/html",
                                "site content".getBytes(StandardCharsets.UTF_8));
                when(storageQuotaService.lockForUser(2L)).thenReturn(new Object());
                when(fileStorageService.createFolderArchive(
                                anyList(),
                                eq(1)))
                                .thenReturn(new FileStorageService.CompressedFile(
                                                "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                                                500L,
                                                250L));
                when(storedFileRepository.save(any(StoredFile.class)))
                                .thenAnswer(invocation -> invocation.getArgument(0));

                StoredFile archive = storedFileService.uploadFolderAsZip(
                                2L,
                                "site",
                                java.util.List.of(html),
                                java.util.List.of("site/index.html"),
                                1);

                assertEquals("site.zip", archive.getOriginalFilename());
                assertEquals("application/zip", archive.getContentType());
                assertEquals(250L, archive.getFileSize());
                assertTrue(archive.isCompressed());
                verify(storageQuotaService).enforceQuotaForUpload(2L, 250L);
        }

        @Test
        void folderUploadRejectsPathsOutsideSelectedFolder() {
                MockMultipartFile html = new MockMultipartFile(
                                "files",
                                "index.html",
                                "text/html",
                                "site".getBytes(StandardCharsets.UTF_8));

                ResponseStatusException exception = assertThrows(
                                ResponseStatusException.class,
                                () -> storedFileService.uploadFolderAsZip(
                                                2L,
                                                "site",
                                                java.util.List.of(html),
                                                java.util.List.of("other/index.html"),
                                                6));

                assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
                verify(fileStorageService, never()).createFolderArchive(
                                anyList(),
                                anyInt());
        }

        @Test
        void saveRejectsStaleVersionWithoutReplacingContent() {
                byte[] original = "before".getBytes(StandardCharsets.UTF_8);
                byte[] updated = "after".getBytes(StandardCharsets.UTF_8);
                when(storageQuotaService.lockForUser(2L)).thenReturn(new Object());
                when(storedFileRepository.findByIdAndUserId(1L, 2L))
                                .thenReturn(Optional.of(file));
                when(fileStorageService.readFileBytes(
                                file.getStoredFilename(),
                                StoredFileService.MAX_EDITOR_FILE_BYTES))
                                .thenReturn(original);

                ResponseStatusException exception = assertThrows(
                                ResponseStatusException.class,
                                () -> storedFileService.updateTextFileContent(
                                                2L,
                                                1L,
                                                "\"" + "0".repeat(64) + "\"",
                                                updated));

                assertEquals(HttpStatus.PRECONDITION_FAILED, exception.getStatusCode());
                verify(fileStorageService, never()).replaceFile(anyString(), any());
                verify(storedFileRepository, never()).save(any(StoredFile.class));
        }

        @Test
        void userCannotReadOrUpdateAnotherUsersFile() {
                byte[] content = "replacement".getBytes(StandardCharsets.UTF_8);
                when(storageQuotaService.lockForUser(3L)).thenReturn(new Object());
                when(storedFileRepository.findByIdAndUserId(1L, 3L))
                                .thenReturn(Optional.empty());

                ResponseStatusException exception = assertThrows(
                                ResponseStatusException.class,
                                () -> storedFileService.updateTextFileContent(
                                                3L,
                                                1L,
                                                "\"" + "0".repeat(64) + "\"",
                                                content));

                assertEquals(HttpStatus.NOT_FOUND, exception.getStatusCode());
                verify(fileStorageService, never()).readFileBytes(anyString(), anyLong());
                verify(fileStorageService, never()).replaceFile(anyString(), any());
        }

        @Test
        void saveRejectsInvalidUtf8ForTextExtension() {
                ResponseStatusException exception = assertThrows(
                                ResponseStatusException.class,
                                () -> storedFileService.updateTextFileContent(
                                                2L,
                                                1L,
                                                "\"" + "0".repeat(64) + "\"",
                                                new byte[] {(byte) 0xff, (byte) 0xfe}));

                assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
                verify(fileStorageService, never()).replaceFile(anyString(), any());
        }

        @Test
        void replacementQuotaChecksNetStorageAndRejectsGrowthOverQuota() {
                AppUser user = new AppUser();
                user.setStorageQuotaBytes(100L);
                when(userRepository.findByIdForUpdate(2L))
                                .thenReturn(Optional.of(user));
                when(storedFileRepository.calculateStorageBytesByUserId(2L))
                                .thenReturn(95L);
                StorageQuotaService quotaService = new StorageQuotaService(
                                userRepository,
                                storedFileRepository,
                                auditLogService,
                                mock(EmailService.class));

                assertDoesNotThrow(
                                () -> quotaService.enforceQuotaForReplacement(
                                                2L, 10L, 15L));
                ResponseStatusException exception = assertThrows(
                                ResponseStatusException.class,
                                () -> quotaService.enforceQuotaForReplacement(
                                                2L, 10L, 16L));

                assertEquals(HttpStatus.CONTENT_TOO_LARGE, exception.getStatusCode());
        }

        @Test
        void fileStorageReportsMissingStoredFilesAsNotFound(@TempDir Path storagePath) {
                FileStorageService storage = new FileStorageService(storagePath.toString());

                ResponseStatusException exception = assertThrows(
                                ResponseStatusException.class,
                                () -> storage.loadFile(
                                                "00000000-0000-0000-0000-000000000000"));

                assertEquals(HttpStatus.NOT_FOUND, exception.getStatusCode());
        }

        @Test
        void fileStorageCanDeleteMetadataForMissingBlob(@TempDir Path storagePath) {
                FileStorageService storage = new FileStorageService(storagePath.toString());

                assertDoesNotThrow(
                                () -> storage.deleteFile(
                                                "00000000-0000-0000-0000-000000000000"));
        }

        @Test
        void fileStorageReplacementCanRestoreOriginalText(@TempDir Path storagePath)
                        throws Exception {
                FileStorageService storage = new FileStorageService(storagePath.toString());
                byte[] original = "original text".getBytes(StandardCharsets.UTF_8);
                String storedName = storage.storeFile(new MockMultipartFile(
                                "file", "note.txt", "text/plain", original));

                FileStorageService.Replacement replacement =
                                storage.replaceFile(
                                                storedName,
                                                "edited text".getBytes(StandardCharsets.UTF_8));
                assertArrayEquals(
                                "edited text".getBytes(StandardCharsets.UTF_8),
                                Files.readAllBytes(storage.loadFile(storedName)));

                storage.rollbackReplacement(replacement);
                assertArrayEquals(original, Files.readAllBytes(storage.loadFile(storedName)));
        }

        @Test
        void fileStorageCreatesSmallerZipCopyWithoutChangingOriginal(
                        @TempDir Path storagePath) throws Exception {
                FileStorageService storage = new FileStorageService(storagePath.toString());
                byte[] original = "repeatable content ".repeat(500).getBytes(StandardCharsets.UTF_8);
                String storedName = storage.storeFile(new MockMultipartFile(
                                "file", "source.txt", "text/plain", original));

                FileStorageService.CompressedFile compressed =
                                storage.createCompressedCopy(storedName, "source.txt", 9);

                assertTrue(compressed.reducedSize());
                assertTrue(compressed.compressedSize() < original.length);
                assertArrayEquals(original, Files.readAllBytes(storage.loadFile(storedName)));
                try (ZipFile zip = new ZipFile(
                                storage.loadFile(compressed.storedFilename()).toFile())) {
                        try (InputStream input = zip.getInputStream(
                                        zip.getEntry("source.txt"))) {
                                assertArrayEquals(original, input.readAllBytes());
                        }
                }
        }

        @Test
        void fileStorageDoesNotKeepZipWhenItWouldBeLarger(@TempDir Path storagePath)
                        throws Exception {
                FileStorageService storage = new FileStorageService(storagePath.toString());
                byte[] original = new byte[1024];
                new Random(42L).nextBytes(original);
                String storedName = storage.storeFile(new MockMultipartFile(
                                "file", "random.bin", "application/octet-stream", original));

                FileStorageService.CompressedFile compressed =
                                storage.createCompressedCopy(storedName, "random.bin", 6);

                assertFalse(compressed.reducedSize());
                assertTrue(compressed.compressedSize() >= compressed.originalSize());
        }

        @Test
        void folderArchiveCompressesTextAndStoresImagesUnchanged(
                        @TempDir Path storagePath) throws Exception {
                FileStorageService storage = new FileStorageService(storagePath.toString());
                byte[] htmlContent = "repeatable html content ".repeat(100)
                                .getBytes(StandardCharsets.UTF_8);
                byte[] imageContent = new byte[] {0, 1, 2, 3, 4};
                MockMultipartFile html = new MockMultipartFile(
                                "files", "index.html", "text/html", htmlContent);
                MockMultipartFile image = new MockMultipartFile(
                                "files", "photo.png", "image/png", imageContent);

                FileStorageService.CompressedFile archive =
                                storage.createFolderArchive(
                                                java.util.List.of(
                                                                new FileStorageService.FolderArchiveEntry(
                                                                                html,
                                                                                "site/index.html"),
                                                                new FileStorageService.FolderArchiveEntry(
                                                                                image,
                                                                                "site/photo.png")),
                                                6);

                try (ZipFile zip = new ZipFile(
                                storage.loadFile(archive.storedFilename()).toFile())) {
                        assertEquals(
                                        ZipEntry.DEFLATED,
                                        zip.getEntry("site/index.html").getMethod());
                        assertEquals(
                                        ZipEntry.STORED,
                                        zip.getEntry("site/photo.png").getMethod());
                        try (InputStream input = zip.getInputStream(
                                        zip.getEntry("site/photo.png"))) {
                                assertArrayEquals(imageContent, input.readAllBytes());
                        }
                }
        }

        @Test
        void userCannotDeleteAnotherUsersFile() {
                when(storedFileRepository.findByIdAndUserId(1L, 3L))
                                .thenReturn(Optional.empty());

                assertThrows(
                                IllegalArgumentException.class,
                                () -> storedFileService.deleteUserFile(3L, 1L));

                verify(fileStorageService, never()).deleteFile(anyString());
                verify(storedFileRepository, never()).delete(any(StoredFile.class));
        }

        @Test
        void deletingOwnFileRemovesMetadata() {
                when(storedFileRepository.findByIdAndUserId(1L, 2L))
                                .thenReturn(Optional.of(file));

                storedFileService.deleteUserFile(2L, 1L);

                verify(fileStorageService).deleteFile(file.getStoredFilename());
                verify(storedFileRepository).delete(file);
        }

        @Test
        void uploadIsRejectedBeforeStoringWhenQuotaExceeded() {
                MockMultipartFile upload = new MockMultipartFile(
                                "file",
                                "big.txt",
                                "text/plain",
                                "hello".getBytes());

                when(storageQuotaService.lockForUser(2L)).thenReturn(new Object());
                doThrow(new ResponseStatusException(
                                HttpStatus.CONTENT_TOO_LARGE,
                                "Upload exceeds your storage quota."))
                                .when(storageQuotaService)
                                .enforceQuotaForUpload(2L, upload.getSize());

                ResponseStatusException exception = assertThrows(
                                ResponseStatusException.class,
                                () -> storedFileService.uploadFile(2L, upload));

                assertEquals(HttpStatus.CONTENT_TOO_LARGE, exception.getStatusCode());
                verify(fileStorageService, never()).storeFile(any());
                verify(storedFileRepository, never()).save(any());
        }

        @Test
        void uploadWithinQuotaStoresFileAndMetadata() {
                MockMultipartFile upload = new MockMultipartFile(
                                "file",
                                "ok.txt",
                                "text/plain",
                                "hello".getBytes());

                when(storageQuotaService.lockForUser(2L)).thenReturn(new Object());
                when(fileStorageService.storeFile(upload))
                                .thenReturn("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
                when(storedFileRepository.save(any(StoredFile.class)))
                                .thenAnswer(invocation -> invocation.getArgument(0));

                StoredFile saved = storedFileService.uploadFile(2L, upload);

                assertEquals("ok.txt", saved.getOriginalFilename());
                assertEquals(upload.getSize(), saved.getFileSize());
                verify(storageQuotaService).enforceQuotaForUpload(2L, upload.getSize());
                verify(fileStorageService).storeFile(upload);
        }

        @Test
        void failedMetadataSaveCleansUpStoredFile() {
                MockMultipartFile upload = new MockMultipartFile(
                                "file",
                                "ok.txt",
                                "text/plain",
                                "hello".getBytes());

                when(storageQuotaService.lockForUser(2L)).thenReturn(new Object());
                when(fileStorageService.storeFile(upload))
                                .thenReturn("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
                when(storedFileRepository.save(any(StoredFile.class)))
                                .thenThrow(new IllegalStateException("database down"));

                assertThrows(
                                IllegalStateException.class,
                                () -> storedFileService.uploadFile(2L, upload));

                verify(fileStorageService)
                                .deleteFile("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        }

        @Test
        void concurrentUploadsAreSerializedPerUser() throws Exception {
                Object sharedLock = new Object();
                AtomicLong usage = new AtomicLong(0L);
                AtomicInteger storedCount = new AtomicInteger();

                when(storageQuotaService.lockForUser(2L)).thenReturn(sharedLock);
                doAnswer(invocation -> {
                        long incoming = invocation.getArgument(1);
                        if (usage.get() + incoming > 8L) {
                                throw new ResponseStatusException(
                                                HttpStatus.CONTENT_TOO_LARGE,
                                                "Upload exceeds your storage quota.");
                        }
                        return null;
                }).when(storageQuotaService).enforceQuotaForUpload(eq(2L), anyLong());

                when(fileStorageService.storeFile(any())).thenReturn(
                                "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
                when(storedFileRepository.save(any(StoredFile.class)))
                                .thenAnswer(invocation -> {
                                        StoredFile stored = invocation.getArgument(0);
                                        usage.addAndGet(stored.getFileSize());
                                        storedCount.incrementAndGet();
                                        return stored;
                                });

                MockMultipartFile first = new MockMultipartFile(
                                "file", "a.txt", "text/plain", "12345".getBytes());
                MockMultipartFile second = new MockMultipartFile(
                                "file", "b.txt", "text/plain", "12345".getBytes());

                CountDownLatch start = new CountDownLatch(1);
                ExecutorService executor = Executors.newFixedThreadPool(2);

                try {
                        Future<Boolean> firstResult = executor.submit(() -> {
                                start.await(2, TimeUnit.SECONDS);
                                try {
                                        storedFileService.uploadFile(2L, first);
                                        return true;
                                } catch (ResponseStatusException ex) {
                                        return false;
                                }
                        });
                        Future<Boolean> secondResult = executor.submit(() -> {
                                start.await(2, TimeUnit.SECONDS);
                                try {
                                        storedFileService.uploadFile(2L, second);
                                        return true;
                                } catch (ResponseStatusException ex) {
                                        return false;
                                }
                        });

                        start.countDown();

                        boolean firstOk = firstResult.get(3, TimeUnit.SECONDS);
                        boolean secondOk = secondResult.get(3, TimeUnit.SECONDS);

                        assertTrue(firstOk ^ secondOk);
                        assertEquals(1, storedCount.get());
                        assertTrue(usage.get() <= 8L);
                } finally {
                        executor.shutdownNow();
                }
        }

        private static String etag(byte[] bytes) throws Exception {
                return HexFormat.of().formatHex(
                                MessageDigest.getInstance("SHA-256").digest(bytes));
        }
}
