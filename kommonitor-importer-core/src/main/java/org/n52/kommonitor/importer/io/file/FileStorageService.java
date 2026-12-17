package org.n52.kommonitor.importer.io.file;

import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.io.FileUtils;
import org.n52.kommonitor.importer.entities.Dataset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.UserDefinedFileAttributeView;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static org.springframework.http.HttpStatus.TOO_MANY_REQUESTS;

/**
 * Provides methods for managing files that may be uploaded and should be stored on the server
 *
 * @author <a href="mailto:s.drost@52north.org">Sebastian Drost</a>
 */
@Component
@ConfigurationProperties("kommonitor.importer")
public class FileStorageService implements InitializingBean {
    public static final String META_MIMETYPE = "meta.mimetype";
    private static final Logger LOG = LoggerFactory.getLogger(FileStorageService.class);
    private static final String UPLOADS = "uploads";
    private static final String RELEASES = "releases";
    private static final Pattern OWNER_HASH = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern RELEASE_NAME = Pattern.compile(
            "analysis-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.(?:csv|xlsx|geojson|zip|xml|gpkg)");

    private Path basePath;
    private boolean ownerScopedUploads;
    private Duration releaseTtl = Duration.ofHours(24);
    private int maxReleasedFiles = 128;
    private final Set<Path> writing = new HashSet<>();
    private final Map<Path, Integer> readers = new HashMap<>();

    public String getFileStorageLocation() {
        return basePath == null ? null : basePath.toString();
    }

    public void setFileStorageLocation(String location) {
        basePath = Path.of(location).toAbsolutePath().normalize();
    }

    public boolean isOwnerScopedUploads() {
        return ownerScopedUploads;
    }

    /** Keeps each user's uploads in a separate directory. Disabled uploads stay in the storage root. */
    public void setOwnerScopedUploads(boolean value) {
        ownerScopedUploads = value;
    }

    public void setReleaseTtl(Duration ttl) {
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("release-ttl must be positive");
        }
        releaseTtl = ttl;
    }

    public void setMaxReleasedFiles(int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("max-released-files must be positive");
        }
        maxReleasedFiles = limit;
    }

    private String currentOwner() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            Principal principal = attributes.getRequest().getUserPrincipal();
            if (principal != null) {
                return principal.getName();
            }
        }
        return null;
    }

    private Path ownerDirectory(String owner, boolean released) throws IOException {
        if (!released && !ownerScopedUploads) {
            return checked(basePath);
        }
        String key = owner == null ? "anonymous" : DigestUtils.sha256Hex(owner);
        return checked(basePath.resolve(released ? RELEASES : UPLOADS).resolve(key));
    }

    private Path checked(Path path) throws IOException {
        for (Path p = path; p != null && p.startsWith(basePath); p = p.getParent()) {
            if (Files.isSymbolicLink(p)) {
                throw new IOException("Invalid upload path");
            }
        }
        return path;
    }

    private Path filePath(String name, String owner) throws IOException {
        if (name == null || name.isBlank()) {
            throw new IOException("Invalid upload name");
        }
        Path root = ownerDirectory(owner, RELEASE_NAME.matcher(name).matches());
        Path path = root.resolve(name).normalize();
        if (!path.startsWith(root) || path.equals(root) || Path.of(name).isAbsolute()) {
            throw new IOException("Invalid upload path");
        }
        if (reserved(path, UPLOADS, root) || reserved(path, RELEASES, root)) {
            // Shared uploads must not reach owner-scoped directories.
            throw new IOException("Invalid upload path");
        }
        return checked(path);
    }

    /** A regular file named uploads stays readable in the shared root; the directories themselves do not. */
    private boolean reserved(Path path, String directory, Path root) {
        Path scoped = basePath.resolve(directory);
        if (!path.startsWith(scoped) || root.startsWith(scoped)) {
            return false;
        }
        return !path.equals(scoped) || RELEASES.equals(directory) || Files.isDirectory(path, NOFOLLOW_LINKS);
    }

    /**
     * Stores a file from a {@link MultipartFile} at the configured base directory
     *
     * @param file {@link MultipartFile} to store
     * @param name name that will be used to store the file
     * @return name of the stored {@link File}
     * @throws IOException
     */
    public String store(MultipartFile file, String name) throws IOException {
        return storeOwned(file, name, currentOwner());
    }

    public String storeOwned(MultipartFile file, String name, String owner) throws IOException {
        String filename = name == null ? file.getOriginalFilename() : name;
        Path destination = filePath(filename, owner);
        if (RELEASE_NAME.matcher(filename).matches()) {
            throw new IOException("Reserved analysis filename");
        }
        Files.createDirectories(destination.getParent());
        write(file, destination);
        return filename;
    }

    private void write(MultipartFile file, Path path) throws IOException {
        try (InputStream input = file.getInputStream()) {
            try (OutputStream output = Files.newOutputStream(path)) {
                input.transferTo(output);
            }
        }
        if (file.getContentType() != null) {
            UserDefinedFileAttributeView attributes =
                    Files.getFileAttributeView(path, UserDefinedFileAttributeView.class);
            attributes.write(META_MIMETYPE, StandardCharsets.UTF_8.encode(file.getContentType()));
        }
    }

    /** Count unpublished writes against the quota while copying outside the admission lock. */
    public String release(MultipartFile file, String name, String owner) throws IOException {
        if (owner == null || owner.isBlank() || !RELEASE_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid analysis release");
        }
        Path path = filePath(name, owner);
        Path part = path.resolveSibling(".release-" + name + ".part");
        synchronized (this) {
            if (Files.isRegularFile(path, NOFOLLOW_LINKS)) {
                // A session can outlive a short release TTL. Its reference still names the same immutable bytes.
                if (expired(path)) {
                    Files.setLastModifiedTime(path, FileTime.from(Instant.now()));
                }
                return name;
            }
            if (cleanupAndCount() >= maxReleasedFiles) {
                throw new ReleaseQuotaExceededException();
            }
            if (writing.contains(part)) {
                throw new ResponseStatusException(
                        TOO_MANY_REQUESTS, "Released analysis file limit reached.");
            }
            Files.createDirectories(path.getParent());
            Files.createFile(part);
            writing.add(part);
        }
        try {
            write(file, part);
            synchronized (this) {
                Files.move(part, path, StandardCopyOption.ATOMIC_MOVE);
            }
            return name;
        } finally {
            synchronized (this) {
                writing.remove(part);
                Files.deleteIfExists(part);
            }
        }
    }

    /**
     * Gets the metadata from a file that are stored as {@link UserDefinedFileAttributeView}
     *
     * @param metaName the name of the metadata
     * @param file     {@link File} to get the metadata from
     * @return requested metadata value
     * @throws IOException
     */
    public String getMetadata(String metaName, File file) throws IOException {
        UserDefinedFileAttributeView view = Files.getFileAttributeView(file.toPath(), UserDefinedFileAttributeView.class);
        ByteBuffer buffer = ByteBuffer.allocate(view.size(metaName));
        view.read(metaName, buffer);
        buffer.flip();
        return StandardCharsets.UTF_8.decode(buffer).toString();
    }

    /**
     * Retrieve a {@link File} from the file storage by a certain name
     *
     * @param name name of the file that should be retrieved
     * @return the requested {@link File}
     */
    public File get(String name) {
        try {
            return getOwned(name, currentOwner());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public synchronized File getOwned(String name, String owner) throws IOException {
        Path path = filePath(name, owner);
        if (RELEASE_NAME.matcher(name).matches() && Files.isRegularFile(path, NOFOLLOW_LINKS) && expired(path)) {
            if (readers.containsKey(path)) {
                throw new NoSuchFileException(name);
            }
            Files.delete(path);
        }
        return path.toFile();
    }

    public Dataset<File> open(String name) throws IOException {
        return openOwned(name, currentOwner());
    }

    public synchronized Dataset<File> openOwned(String name, String owner) throws IOException {
        File file = getOwned(name, owner);
        if (!file.isFile()) {
            throw new NoSuchFileException(name);
        }
        if (!RELEASE_NAME.matcher(name).matches()) {
            return new Dataset<>(file);
        }
        Path path = file.toPath();
        readers.merge(path, 1, Integer::sum);
        return new Dataset<>(file, () -> releaseReader(path));
    }

    private synchronized void releaseReader(Path path) {
        readers.computeIfPresent(path, (key, count) -> count == 1 ? null : count - 1);
    }

    /**
     * Retrieve all files from the file storage
     *
     * @return {@link Collection<File>} for all files from the file storage
     */
    public synchronized Collection<File> getAll() {
        String owner = currentOwner();
        List<File> files = new ArrayList<>();
        try {
            for (boolean released : List.of(false, true)) {
                Path root = ownerDirectory(owner, released);
                if (!Files.isDirectory(root, NOFOLLOW_LINKS)) {
                    continue;
                }
                try (DirectoryStream<Path> entries = Files.newDirectoryStream(root)) {
                    for (Path file : entries) {
                        if (Files.isRegularFile(file, NOFOLLOW_LINKS)
                                && (!released
                                || RELEASE_NAME
                                                        .matcher(file.getFileName()
                                                                .toString())
                                                        .matches()
                                                && !expired(file))) {
                            files.add(file.toFile());
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return files;
    }

    /**
     * Deletes a {@link File} from the file storage by its name
     *
     * @param name the name of the file to delete
     * @throws IOException if the given file could not be deleted
     */
    public void delete(String name) throws IOException {
        deleteOwned(name, currentOwner());
    }

    public synchronized void deleteOwned(String name, String owner) throws IOException {
        Path path = getOwned(name, owner).toPath();
        if (readers.containsKey(path)) {
            throw new IOException("Upload is in use");
        }
        Files.delete(path);
    }

    /**
     * Clears the whole file storage
     *
     * @throws IOException if cleaning was not succesfull
     */
    public synchronized void clearStorage() throws IOException {
        Path uploads = ownerDirectory(currentOwner(), false);
        if (ownerScopedUploads && Files.isDirectory(uploads, NOFOLLOW_LINKS)) {
            FileUtils.deleteDirectory(uploads.toFile());
        }
        for (File file : getAll()) {
            delete(file.getName());
        }
    }

    private boolean expired(Path path) throws IOException {
        return !Files.getLastModifiedTime(path, NOFOLLOW_LINKS)
                .toInstant()
                .plus(releaseTtl)
                .isAfter(Instant.now());
    }

    @Scheduled(fixedDelay = 60000)
    public synchronized void cleanupReleases() throws IOException {
        cleanupAndCount();
    }

    private long cleanupAndCount() throws IOException {
        Path releases = checked(basePath.resolve(RELEASES));
        if (!Files.isDirectory(releases, NOFOLLOW_LINKS)) {
            return 0;
        }
        long count = 0;
        try (DirectoryStream<Path> owners = Files.newDirectoryStream(releases)) {
            for (Path owner : owners) {
                if (!OWNER_HASH.matcher(owner.getFileName().toString()).matches()
                        || !Files.isDirectory(owner, NOFOLLOW_LINKS)) {
                    continue;
                }
                try (DirectoryStream<Path> entries = Files.newDirectoryStream(owner)) {
                    for (Path file : entries) {
                        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) {
                            continue;
                        }
                        String name = file.getFileName().toString();
                        if (name.startsWith(".release-") && name.endsWith(".part")) {
                            if (writing.contains(file)) {
                                count++;
                            } else {
                                Files.delete(file);
                            }
                            continue;
                        }
                        if (!RELEASE_NAME.matcher(name).matches()) {
                            continue;
                        }
                        if (!readers.containsKey(file) && expired(file)) {
                            Files.delete(file);
                        } else {
                            count++;
                        }
                    }
                }
                try {
                    Files.delete(owner);
                } catch (DirectoryNotEmptyException occupied) {
                    /* Still contains releases. */
                }
            }
        }
        return count;
    }

    @Override
    public void afterPropertiesSet() throws IOException {
        Files.createDirectories(checked(basePath));
        Path backup = null;
        for (String name : ownerScopedUploads ? List.of(UPLOADS, RELEASES) : List.of(RELEASES)) {
            Path directory = basePath.resolve(name);
            try {
                checked(directory);
                if (Files.isRegularFile(directory, NOFOLLOW_LINKS)) {
                    if (backup == null) {
                        backup = Files.createDirectory(
                                basePath.resolve("legacy-" + Instant.now().toEpochMilli()));
                    }
                    Path saved = Files.move(directory, backup.resolve(name));
                    LOG.warn("Moved legacy upload from {} to {}", directory, saved);
                }
                Files.createDirectories(directory);
                if (!Files.isReadable(directory) || !Files.isWritable(directory) || !Files.isExecutable(directory)) {
                    throw new IOException("Storage directory requires read, write and traversal access");
                }
            } catch (IOException failure) {
                throw new IOException(
                        "Cannot initialize storage directory " + directory + ": " + failure.getMessage(), failure);
            }
        }
        LOG.info("File storage location: {}", basePath);
    }
}
