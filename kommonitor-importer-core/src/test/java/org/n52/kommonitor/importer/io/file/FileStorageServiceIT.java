package org.n52.kommonitor.importer.io.file;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author <a href="mailto:s.drost@52north.org">Sebastian Drost</a>
 */
public class FileStorageServiceIT {
    @TempDir
    Path directory;

    private FileStorageService storage;

    @BeforeEach
    void initialize() throws IOException {
        storage = new FileStorageService();
        storage.setOwnerScopedUploads(true);
        storage.setFileStorageLocation(directory.toString());
        storage.afterPropertiesSet();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setUserPrincipal(() -> "alice");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @AfterEach
    void resetRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    private MockMultipartFile upload(String name) {
        return new MockMultipartFile("file", name, "text/xml", "test content".getBytes());
    }

    @Test
    @DisplayName("Test storage returns handle and metadata")
    void testStorageReturnsHandleAndMetadata() throws Exception {
        String name = storage.store(upload("original.xml"), "display.xml");
        assertEquals("display.xml", name);
        assertTrue(storage.get(name).exists());
        assertEquals("text/xml", storage.getMetadata(FileStorageService.META_MIMETYPE, storage.get(name)));
        assertThrows(IOException.class, () -> storage.getMetadata("missing", storage.get(name)));
        storage.delete(name);
        assertFalse(storage.get(name).exists());
    }

    @Test
    @DisplayName("Test storage uses original name and owner scoped listing")
    void testStorageUsesOriginalNameAndOwnerScopedListing() throws Exception {
        String own = storage.store(upload("original.xml"), null);
        String other = storage.storeOwned(upload("other.xml"), null, "bob");
        assertEquals("original.xml", own);
        assertEquals(
                List.of(own),
                storage.getAll().stream().map(File::getName).toList());
        assertFalse(storage.get(other).exists());
        storage.clearStorage();
        assertFalse(storage.get(own).exists());
        assertTrue(storage.getOwned(other, "bob").exists());
    }

    @Test
    @DisplayName("Test missing files cannot be deleted")
    void testMissingFilesCannotBeDeleted() {
        assertThrows(IOException.class, () -> storage.delete("missing.xml"));
    }

    @Test
    @DisplayName("Test storage works without request context")
    void testStorageWorksWithoutRequestContext() {
        RequestContextHolder.resetRequestAttributes();
        assertDoesNotThrow(() -> storage.store(upload("original.xml"), null));
    }
}
