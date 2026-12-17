package org.n52.kommonitor.importer.io.file;

import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.n52.kommonitor.importer.entities.Dataset;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

public class FileStorageSecurityTest {

    @TempDir
    Path directory;

    private FileStorageService storage;

    @BeforeEach
    void setup() throws IOException {
        storage = new FileStorageService();
        storage.setOwnerScopedUploads(true);
        storage.setFileStorageLocation(directory.toString());
        storage.afterPropertiesSet();
    }

    private FileStorageService shared(Path root) throws IOException {
        FileStorageService service = new FileStorageService();
        service.setFileStorageLocation(root.toString());
        service.afterPropertiesSet();
        return service;
    }

    @Test
    @DisplayName("Test shared uploads are listed deleted and cleared for every owner")
    void testSharedUploadsAreListedDeletedAndClearedForEveryOwner() throws Exception {
        Path root = Files.createDirectory(directory.resolve("shared-lifecycle"));
        FileStorageService shared = shared(root);
        String first = shared.storeOwned(upload((byte) 1), "first.csv", "alice");
        String second = shared.storeOwned(upload((byte) 2), "second.csv", "bob");
        shared.storeOwned(upload((byte) 3), "first.csv", "bob");
        Assertions.assertArrayEquals(new byte[] {3}, Files.readAllBytes(shared.getOwned(first, "alice").toPath()));
        String released = shared.release(upload((byte) 4), releaseName(), "alice");
        Assertions.assertEquals(
                List.of("first.csv", "second.csv"),
                shared.getAll().stream().map(File::getName).sorted().toList());
        shared.deleteOwned(second, "alice");
        Assertions.assertFalse(Files.exists(root.resolve(second)));
        shared.clearStorage();
        Assertions.assertFalse(Files.exists(root.resolve(first)));
        Assertions.assertTrue(Files.isDirectory(root.resolve("releases")));
        Assertions.assertTrue(shared.getOwned(released, "alice").isFile());
    }

    @Test
    @DisplayName("Test shared uploads cannot reach reserved directories")
    void testSharedUploadsCannotReachReservedDirectories() throws Exception {
        Path root = Files.createDirectory(directory.resolve("shared-reserved"));
        FileStorageService shared = shared(root);
        String released = shared.release(upload((byte) 1), releaseName(), "alice");
        String owner;
        try (DirectoryStream<Path> owners = Files.newDirectoryStream(root.resolve("releases"))) {
            owner = owners.iterator().next().getFileName().toString();
        }
        for (String name : List.of(
                "releases",
                "./releases",
                "releases/" + owner,
                "./releases/" + owner + "/" + released,
                "uploads/" + owner + "/test.csv")) {
            Assertions.assertThrows(IOException.class, () -> shared.openOwned(name, "bob"), name);
            Assertions.assertThrows(IOException.class, () -> shared.deleteOwned(name, "bob"), name);
            Assertions.assertThrows(IOException.class, () -> shared.storeOwned(upload((byte) 2), name, "bob"), name);
        }
        Files.createDirectory(root.resolve("uploads"));
        Assertions.assertThrows(IOException.class, () -> shared.deleteOwned("uploads", "bob"));
        Assertions.assertTrue(Files.isDirectory(root.resolve("releases")));
        Assertions.assertArrayEquals(new byte[] {1}, Files.readAllBytes(shared.getOwned(released, "alice").toPath()));
    }

    @Test
    @DisplayName("Test shared startup keeps a regular uploads file and moves a regular releases file")
    void testSharedStartupKeepsRegularUploadsFileAndMovesRegularReleasesFile() throws Exception {
        Path root = Files.createDirectory(directory.resolve("shared-startup"));
        Files.writeString(root.resolve("uploads"), "old upload");
        Files.writeString(root.resolve("releases"), "old release");
        FileStorageService shared = shared(root);
        Assertions.assertEquals("old upload", Files.readString(shared.getOwned("uploads", "alice").toPath()));
        Assertions.assertTrue(Files.isDirectory(root.resolve("releases")));
        Path backup;
        try (DirectoryStream<Path> backups = Files.newDirectoryStream(root, "legacy-*")) {
            backup = backups.iterator().next();
        }
        Assertions.assertEquals("old release", Files.readString(backup.resolve("releases")));
    }

    @Test
    @DisplayName("Test shared uploads keep the flat storage layout")
    void testSharedUploadsKeepTheFlatStorageLayout() throws Exception {
        Path root = Files.createDirectory(directory.resolve("shared-storage"));
        Files.writeString(root.resolve("table.csv"), "old table");
        FileStorageService shared = shared(root);
        Assertions.assertFalse(Files.exists(root.resolve("uploads")));
        Assertions.assertEquals("old table", Files.readString(shared.getOwned("table.csv", "alice").toPath()));
        String name = shared.storeOwned(upload((byte) 1), null, "alice");
        Assertions.assertTrue(Files.isRegularFile(root.resolve(name)));
        Assertions.assertTrue(shared.getOwned(name, "bob").isFile());
        String released = shared.release(upload((byte) 2), releaseName(), "alice");
        Assertions.assertFalse(shared.getOwned(released, "bob").isFile());
        try (DirectoryStream<Path> owners = Files.newDirectoryStream(root.resolve("releases"))) {
            String nested = "releases/" + owners.iterator().next().getFileName() + "/" + released;
            Assertions.assertThrows(IOException.class, () -> shared.openOwned(nested, "bob"));
            Assertions.assertThrows(IOException.class, () -> shared.storeOwned(upload((byte) 3), nested, "bob"));
        }
    }

    private MockMultipartFile upload(byte value) {
        return new MockMultipartFile("file", "test.csv", "text/csv", new byte[] {value});
    }

    private String releaseName() {
        return "analysis-" + UUID.randomUUID() + ".csv";
    }

    @Test
    @DisplayName("Test upgrade preserves flat files and opens both storage directories")
    void testUpgradePreservesFlatFilesAndOpensBothStorageDirectories() throws Exception {
        Path root = Files.createDirectory(directory.resolve("old-storage"));
        Files.writeString(root.resolve("uploads"), "old upload");
        Files.writeString(root.resolve("releases"), "old release");
        Files.writeString(root.resolve("table.csv"), "old table");
        storage.setFileStorageLocation(root.toString());
        storage.afterPropertiesSet();

        Assertions.assertTrue(Files.isDirectory(root.resolve("uploads")), "uploads must be a directory after startup");
        Assertions.assertTrue(
                Files.isDirectory(root.resolve("releases")), "releases must be a directory after startup");
        Path backup;
        try (DirectoryStream<Path> backups = Files.newDirectoryStream(root, "legacy-*")) {
            backup = backups.iterator().next();
        }
        Assertions.assertEquals("old upload", Files.readString(backup.resolve("uploads")));
        Assertions.assertEquals("old release", Files.readString(backup.resolve("releases")));
        Assertions.assertEquals("old table", Files.readString(root.resolve("table.csv")));
        Assertions.assertTrue(storage.getAll().isEmpty());
        for (String name : List.of("uploads", "releases", "table.csv")) {
            Assertions.assertThrows(NoSuchFileException.class, () -> storage.openOwned(name, "alice"));
        }
        String uploaded = storage.storeOwned(upload((byte) 1), "uploads", "alice");
        String released = storage.release(upload((byte) 2), releaseName(), "alice");
        storage.afterPropertiesSet();
        Assertions.assertArrayEquals(
                new byte[] {1},
                Files.readAllBytes(storage.getOwned(uploaded, "alice").toPath()));
        Assertions.assertArrayEquals(
                new byte[] {2},
                Files.readAllBytes(storage.getOwned(released, "alice").toPath()));
    }

    @Test
    @DisplayName("Test startup rejects linked storage directory")
    void testStartupRejectsLinkedStorageDirectory() throws Exception {
        Path root = Files.createDirectory(directory.resolve("linked-storage"));
        Path releases = root.resolve("releases");
        Files.createSymbolicLink(releases, directory);
        storage.setFileStorageLocation(root.toString());

        IOException error = Assertions.assertThrows(IOException.class, storage::afterPropertiesSet);
        Assertions.assertTrue(error.getMessage().contains(releases.toString()), error::getMessage);
        Assertions.assertTrue(Files.isSymbolicLink(releases));
    }

    @Test
    @DisplayName("Test ordinary uploads with the same name are independent and do not expire")
    void testOrdinaryUploadsWithTheSameNameAreIndependentAndDoNotExpire() throws Exception {
        String name = storage.storeOwned(upload((byte) 1), null, "alice");
        Assertions.assertEquals("test.csv", name);
        Assertions.assertFalse(storage.getOwned(name, "bob").isFile());
        Assertions.assertEquals(name, storage.storeOwned(upload((byte) 2), null, "bob"));
        Path bob = storage.getOwned(name, "bob").toPath();
        Files.setLastModifiedTime(bob, FileTime.fromMillis(0));
        storage.cleanupReleases();
        Assertions.assertArrayEquals(
                new byte[] {1},
                Files.readAllBytes(storage.getOwned(name, "alice").toPath()));
        Assertions.assertArrayEquals(new byte[] {2}, Files.readAllBytes(bob));
    }

    @Test
    @DisplayName("Test rejects traversal")
    void testRejectsTraversal() {
        Assertions.assertThrows(
                IOException.class, () -> storage.storeOwned(upload((byte) 1), "../outside.csv", "alice"));
    }

    @Test
    @DisplayName("Test rejects symlink")
    void testRejectsSymlink() throws Exception {
        String name = storage.storeOwned(upload((byte) 1), null, "alice");
        Path file = storage.getOwned(name, "alice").toPath();
        Files.delete(file);
        try {
            Files.createSymbolicLink(file, directory.resolve("outside"));
        } catch (FileSystemException | UnsupportedOperationException | SecurityException denied) {
            Assumptions.assumeTrue(false, "Symlink creation unavailable on this host");
        }
        Assertions.assertThrows(IOException.class, () -> storage.getOwned(name, "alice"));
    }

    @Test
    @DisplayName("Test expiry blocks new imports and keeps quota until last reader finishes")
    void testExpiryBlocksNewImportsAndKeepsQuotaUntilLastReaderFinishes() throws Exception {
        storage.setMaxReleasedFiles(1);
        String name = storage.release(upload((byte) 1), releaseName(), "alice");
        Path path = storage.getOwned(name, "alice").toPath();
        try (Dataset<File> first = storage.openOwned(name, "alice")) {
            try (Dataset<File> second = storage.openOwned(name, "alice")) {
                Files.setLastModifiedTime(path, FileTime.fromMillis(0));
                storage.cleanupReleases();
                Assertions.assertThrows(NoSuchFileException.class, () -> storage.openOwned(name, "alice"));
                Assertions.assertArrayEquals(
                        new byte[] {1}, Files.readAllBytes(second.getData().toPath()));
            }
            storage.cleanupReleases();
            Assertions.assertTrue(first.getData().isFile());
            Assertions.assertEquals(
                    429,
                    Assertions.assertThrows(
                                    ResponseStatusException.class,
                                    () -> storage.release(upload((byte) 2), releaseName(), "bob"))
                            .getStatusCode()
                            .value());
        }
        storage.cleanupReleases();
        Assertions.assertFalse(Files.exists(path));
        Assertions.assertNotNull(storage.release(upload((byte) 2), releaseName(), "bob"));
    }

    @Test
    @DisplayName("Test unfinished writes are counted but cannot be read or reaped")
    void testUnfinishedWritesAreCountedButCannotBeReadOrReaped() throws Exception {
        storage.setMaxReleasedFiles(1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        MockMultipartFile file = spy(upload((byte) 1));
        doAnswer(call -> {
                    entered.countDown();
                    Assertions.assertTrue(resume.await(5, TimeUnit.SECONDS));
                    return call.callRealMethod();
                })
                .when(file)
                .getInputStream();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        String name = releaseName();
        try {
            Future<String> pending = executor.submit(() -> storage.release(file, name, "alice"));
            Assertions.assertTrue(entered.await(5, TimeUnit.SECONDS));
            storage.cleanupReleases();
            Assertions.assertThrows(NoSuchFileException.class, () -> storage.openOwned(name, "alice"));
            Assertions.assertEquals(
                    429,
                    Assertions.assertThrows(
                                    ResponseStatusException.class,
                                    () -> storage.release(upload((byte) 2), releaseName(), "bob"))
                            .getStatusCode()
                            .value());
            resume.countDown();
            Assertions.assertEquals(name, pending.get(5, TimeUnit.SECONDS));
            Assertions.assertArrayEquals(
                    new byte[] {1},
                    Files.readAllBytes(storage.getOwned(name, "alice").toPath()));
        } finally {
            resume.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    @DisplayName("Test cleanup after restart removes expired releases and abandoned writes")
    void testCleanupAfterRestartRemovesExpiredReleasesAndAbandonedWrites() throws Exception {
        String name = storage.release(upload((byte) 1), releaseName(), "alice");
        Path path = storage.getOwned(name, "alice").toPath();
        Files.setLastModifiedTime(path, FileTime.fromMillis(0));
        Path part = Files.createFile(path.resolveSibling(".release-" + releaseName() + ".part"));
        FileStorageService restarted = new FileStorageService();
        restarted.setOwnerScopedUploads(true);
        restarted.setFileStorageLocation(directory.toString());
        restarted.afterPropertiesSet();
        restarted.cleanupReleases();
        Assertions.assertFalse(Files.exists(path));
        Assertions.assertFalse(Files.exists(part));
    }
}
