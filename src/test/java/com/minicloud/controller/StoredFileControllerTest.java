package com.minicloud.controller;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.minicloud.service.StoredFileService;
import com.minicloud.entity.StoredFile;
import java.time.Instant;
import java.util.Map;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

@ExtendWith(MockitoExtension.class)
class StoredFileControllerTest {

    @Mock
    private StoredFileService storedFileService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        StoredFileController controller = new StoredFileController(storedFileService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setCustomArgumentResolvers(
                        new FixedJwtArgumentResolver(createUserJwt()))
                .build();
    }

    @Test
    void contentReadUsesAuthenticatedOwnerAndReturnsVersion() throws Exception {
        byte[] bytes = "private text".getBytes();
        when(storedFileService.readUserFileContent(7L, 15L))
                .thenReturn(new StoredFileService.FileContent(
                        bytes,
                        "a".repeat(64)));

        mockMvc.perform(get("/api/files/15/content"))
                .andExpect(status().isOk())
                .andExpect(content().bytes(bytes))
                .andExpect(header().string(HttpHeaders.ETAG, "\"" + "a".repeat(64) + "\""))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));

        verify(storedFileService).readUserFileContent(7L, 15L);
    }

    @Test
    void contentUpdateRequiresVersionAndReturnsUpdatedVersion() throws Exception {
        byte[] bytes = "saved text".getBytes();
        when(storedFileService.updateTextFileContent(
                7L,
                15L,
                "\"current-version\"",
                bytes))
                .thenReturn("b".repeat(64));

        mockMvc.perform(put("/api/files/15/content")
                        .header(HttpHeaders.IF_MATCH, "\"current-version\"")
                        .contentType("application/octet-stream")
                        .content(bytes))
                .andExpect(status().isNoContent())
                .andExpect(header().string(HttpHeaders.ETAG, "\"" + "b".repeat(64) + "\""));

        verify(storedFileService).updateTextFileContent(
                7L,
                15L,
                "\"current-version\"",
                bytes);
    }

    @Test
    void editorSaveAsUsesAuthenticatedUserAndRawTextBody() throws Exception {
        byte[] bytes = "copy content".getBytes();
        when(storedFileService.saveTextFile(
                eq(7L),
                eq("copy.txt"),
                any(byte[].class)))
                .thenReturn(new StoredFile());

        mockMvc.perform(post("/api/files/editor-copy")
                        .param("filename", "copy.txt")
                        .contentType("application/octet-stream")
                        .content(bytes))
                .andExpect(status().isOk());

        verify(storedFileService).saveTextFile(
                eq(7L),
                eq("copy.txt"),
                any(byte[].class));
    }

    @Test
    void compressedCopyUsesAuthenticatedOwner() throws Exception {
        when(storedFileService.createCompressedCopy(7L, 15L, 9))
                .thenReturn(new StoredFile());

        mockMvc.perform(post("/api/files/15/compress")
                        .param("compressionLevel", "9"))
                .andExpect(status().isOk());

        verify(storedFileService).createCompressedCopy(7L, 15L, 9);
    }

    @Test
    void folderUploadPreservesClientPathsAndCompressionChoice() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "files",
                "index.html",
                "text/html",
                "<html/>".getBytes());
        when(storedFileService.uploadFolderAsZip(
                eq(7L),
                eq("site"),
                any(),
                any(),
                eq(1)))
                .thenReturn(new StoredFile());

        mockMvc.perform(multipart("/api/files/folder")
                        .file(file)
                        .param("folderName", "site")
                        .param("compressionLevel", "1")
                        .param("paths", "site/index.html"))
                .andExpect(status().isOk());

        verify(storedFileService).uploadFolderAsZip(
                eq(7L),
                eq("site"),
                any(),
                any(),
                eq(1));
    }

    private static Jwt createUserJwt() {
        return new Jwt(
                "test-token",
                Instant.now(),
                Instant.now().plusSeconds(300),
                Map.of("alg", "none"),
                Map.of("userId", 7L, "role", "USER"));
    }

    private static final class FixedJwtArgumentResolver
            implements HandlerMethodArgumentResolver {

        private final Jwt jwt;

        private FixedJwtArgumentResolver(Jwt jwt) {
            this.jwt = jwt;
        }

        @Override
        public boolean supportsParameter(MethodParameter parameter) {
            return parameter.hasParameterAnnotation(AuthenticationPrincipal.class)
                    && parameter.getParameterType().equals(Jwt.class);
        }

        @Override
        public Object resolveArgument(
                MethodParameter parameter,
                ModelAndViewContainer mavContainer,
                NativeWebRequest webRequest,
                WebDataBinderFactory binderFactory) {
            return jwt;
        }
    }
}
