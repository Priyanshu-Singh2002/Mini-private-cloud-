package com.minicloud.controller;

import com.minicloud.entity.StoredFile;
import com.minicloud.service.StoredFileService;

import org.springframework.core.io.Resource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/files")
public class StoredFileController {

    private final StoredFileService storedFileService;

    public StoredFileController(StoredFileService storedFileService) {
        this.storedFileService = storedFileService;
    }

    @PostMapping("/upload")
    public ResponseEntity<StoredFile> uploadFile(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam("file") MultipartFile file) {

        Long userId = getUserId(jwt);

        StoredFile storedFile =
                storedFileService.uploadFile(userId, file);

        return ResponseEntity.ok(storedFile);
    }

    @PostMapping(
            value = "/folder",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<StoredFile> uploadFolder(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam("folderName") String folderName,
            @RequestParam("compressionLevel") int compressionLevel,
            @RequestParam("files") List<MultipartFile> files,
            @RequestParam("paths") List<String> paths) {
        Long userId = getUserId(jwt);
        StoredFile storedFile = storedFileService.uploadFolderAsZip(
                userId,
                folderName,
                files,
                paths,
                compressionLevel);
        return ResponseEntity.ok(storedFile);
    }

    @GetMapping
    public ResponseEntity<List<StoredFile>> getUserFiles(
            @AuthenticationPrincipal Jwt jwt) {

        Long userId = getUserId(jwt);

        return ResponseEntity.ok(
                storedFileService.getUserFiles(userId));
    }

    @GetMapping("/{id}/content")
    public ResponseEntity<byte[]> readFileContent(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id) {
        Long userId = getUserId(jwt);
        StoredFileService.FileContent content =
                storedFileService.readUserFileContent(userId, id);

        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.ETAG, "\"" + content.etag() + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(content.bytes());
    }

    @PutMapping(
            value = "/{id}/content",
            consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ResponseEntity<Void> updateFileContent(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false)
                    String ifMatch,
            HttpServletRequest request) {
        Long userId = getUserId(jwt);
        byte[] content = readBoundedRequestBody(request);
        String etag = storedFileService.updateTextFileContent(
                userId,
                id,
                ifMatch,
                content);

        return ResponseEntity.noContent()
                .header(HttpHeaders.ETAG, "\"" + etag + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .build();
    }

    @PostMapping(
            value = "/editor-copy",
            consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ResponseEntity<StoredFile> saveEditorCopy(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam("filename") String filename,
            HttpServletRequest request) {
        Long userId = getUserId(jwt);
        byte[] content = readBoundedRequestBody(request);
        StoredFile savedFile = storedFileService.saveTextFile(
                userId,
                filename,
                content);
        return ResponseEntity.ok(savedFile);
    }

    @PostMapping("/{id}/compress")
    public ResponseEntity<StoredFile> createCompressedCopy(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id,
            @RequestParam(defaultValue = "6") int compressionLevel) {
        Long userId = getUserId(jwt);
        StoredFile compressedFile =
                storedFileService.createCompressedCopy(
                        userId,
                        id,
                        compressionLevel);
        return ResponseEntity.ok(compressedFile);
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<Resource> downloadFile(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id) {

        Long userId = getUserId(jwt);

        StoredFile storedFile =
                storedFileService.getUserFile(userId, id);

        Path filePath =
                storedFileService.getDownloadPath(userId, id);

        Resource resource = new FileSystemResource(filePath);

        String contentType = storedFile.getContentType();

        MediaType mediaType;
        try {
            mediaType = MediaType.parseMediaType(contentType);
        } catch (IllegalArgumentException ex) {
            mediaType = MediaType.APPLICATION_OCTET_STREAM;
        }

        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(
                        storedFile.getOriginalFilename(),
                        StandardCharsets.UTF_8)
                .build();

        return ResponseEntity.ok()
                .contentType(mediaType)
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        disposition.toString())
                .body(resource);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteFile(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id) {

        Long userId = getUserId(jwt);

        storedFileService.deleteUserFile(userId, id);

        return ResponseEntity.noContent().build();
    }

    private Long getUserId(Jwt jwt) {
        if (jwt == null) {
            throw new IllegalStateException(
                    "Authenticated JWT is required.");
        }

        Object userIdClaim = jwt.getClaim("userId");

        if (!(userIdClaim instanceof Number number)) {
            throw new IllegalStateException(
                    "JWT does not contain a valid userId.");
        }

        return number.longValue();
    }

    private static byte[] readBoundedRequestBody(HttpServletRequest request) {
        try {
            long contentLength = request.getContentLengthLong();
            if (contentLength > StoredFileService.MAX_EDITOR_FILE_BYTES) {
                throw new ResponseStatusException(
                        HttpStatus.CONTENT_TOO_LARGE,
                        "Text files up to 5 MiB can be edited in the browser.");
            }

            byte[] content = request.getInputStream().readNBytes(
                    (int) StoredFileService.MAX_EDITOR_FILE_BYTES + 1);
            if (content.length > StoredFileService.MAX_EDITOR_FILE_BYTES) {
                throw new ResponseStatusException(
                        HttpStatus.CONTENT_TOO_LARGE,
                        "Text files up to 5 MiB can be edited in the browser.");
            }
            return content;
        } catch (IOException ex) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Could not read the file content.",
                    ex);
        }
    }
}