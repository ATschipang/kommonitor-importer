package org.n52.kommonitor.importer.api.analysis;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.n52.kommonitor.importer.analysis.AnalysisBudget;
import org.n52.kommonitor.importer.analysis.AnalysisModels;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Document;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Preview;
import org.n52.kommonitor.importer.analysis.AnalysisModels.PreviewRequest;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Reference;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Request;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Source;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Target;
import org.n52.kommonitor.importer.analysis.AnalysisRejectedException;
import org.n52.kommonitor.importer.analysis.AnalysisTargetAccess;
import org.n52.kommonitor.importer.analysis.CrsCandidates;
import org.n52.kommonitor.importer.analysis.PreviewService;
import org.n52.kommonitor.importer.analysis.SourceInspector;
import org.n52.kommonitor.importer.converter.AbstractTableConverter;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.io.datasource.AbstractDataSourceRetriever;
import org.n52.kommonitor.importer.io.datasource.DataSourceRetrieverRepository;
import org.n52.kommonitor.importer.io.file.FileStorageService;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.DataSourceDefinitionType;
import org.n52.kommonitor.models.ParameterValueType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.unit.DataSize;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.ObjectMapper;

/** Owner-bound immutable snapshots, bounded in size/count/time, used exclusively for read-only conversion. */
@Service
@EnableScheduling
public class AnalysisSessionService {

    private record Session(
            String owner, Path path, String mime, String filename, Target target, Instant expiresAt) {}

    private final Map<String, Session> sessions = new LinkedHashMap<>();
    private final FileStorageService storage;
    private final DataSourceRetrieverRepository retrievers;
    private final SourceInspector inspector;
    private final PreviewService previews;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final AnalysisTargetAccess access;
    private final AnalysisCalls calls = new AnalysisCalls();

    @Value("${kommonitor.importer.analysis.timeout-seconds:120}")
    private long timeoutSeconds = 120;

    @Value("${spring.servlet.multipart.max-file-size:500MB}")
    private DataSize maxSourceSize =
            DataSize.ofMegabytes(500);

    @Value("${kommonitor.importer.analysis.max-sessions:8}")
    private int maxSessions = 8;

    @Value("${kommonitor.importer.analysis.max-sessions-per-owner:2}")
    private int maxPerOwner = 2;

    @Value("${kommonitor.importer.analysis.ttl-seconds:900}")
    private long ttlSeconds = 900;

    @Autowired
    public AnalysisSessionService(
            FileStorageService storage,
            DataSourceRetrieverRepository retrievers,
            SourceInspector inspector,
            PreviewService previews,
            ObjectMapper mapper,
            AnalysisTargetAccess access) {
        this(storage, retrievers, inspector, previews, mapper, Clock.systemUTC(), access);
    }

    AnalysisSessionService(
            FileStorageService storage,
            DataSourceRetrieverRepository retrievers,
            SourceInspector inspector,
            PreviewService previews,
            ObjectMapper mapper,
            Clock clock,
            AnalysisTargetAccess access) {
        this.storage = storage;
        this.retrievers = retrievers;
        this.inspector = inspector;
        this.previews = previews;
        this.mapper = mapper;
        this.clock = clock;
        this.access = access;
    }
    // Serial admission also bounds concurrent parser/network allocations independently of servlet thread count.
    public Map<String, Object> analyze(String owner, Request request, MultipartFile upload) throws Exception {
        return calls.run(timeoutSeconds * 1000, maxSourceSize.toBytes(), () -> analyzeWork(owner, request, upload));
    }

    private synchronized Map<String, Object> analyzeWork(String owner, Request request, MultipartFile upload)
            throws Exception {
        requireOwner(owner);
        expire();
        if (sessions.size() >= maxSessions
                || sessions.values().stream().filter(s -> s.owner.equals(owner)).count() >= maxPerOwner) {
            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS, "Analysis session limit reached. Close old sessions.");
        }
        if (request == null || request.converter == null || request.converter.getMimeType() == null) {
            throw new IllegalArgumentException("Converter and format required.");
        }
        // Clients may bind a target early. Source-first preparation only inspects
        // caller-provided bytes; target authorization belongs to the final preview.
        boolean targetBound = request.target != null;
        if (targetBound) {
            access.requireWrite(request.target);
        }
        ConverterDefinitionType definition = normalize(request);
        if ("application/vnd.ms-excel".equals(definition.getMimeType())
                || (upload != null
                        && upload.getOriginalFilename() != null
                        && upload.getOriginalFilename().toLowerCase(Locale.ROOT).endsWith(".xls"))) {
            throw new AnalysisRejectedException(
                    400,
                    "XLS_NOT_SUPPORTED",
                    "XLS is not supported. Save the file as XLSX.");
        }
        Path snapshot = Files.createTempFile("analysis-source-", ".data");
        boolean retained = false;
        try {
            byte[] bytes = null;
            String displayName = null;
            DataSourceDefinitionType source = request.dataSource;
            boolean stage = false;
            if (upload != null) {
                if (source != null) {
                    throw new IllegalArgumentException("Provide either a file or a data source.");
                }
                if (upload.getSize() > maxSourceSize.toBytes()) {
                    throw sizeLimit();
                }
                try (InputStream input = upload.getInputStream()) {
                    copyBounded(input, snapshot);
                }
                displayName = upload.getOriginalFilename();
                stage = true;
            } else {
                if (source == null || source.getType() == null) {
                    throw new IllegalArgumentException("Source required.");
                }
                if (source.getType() == DataSourceDefinitionType.TypeEnum.FILE) {
                    // Named FILE analyses retain the target-bound request contract.
                    if (!targetBound) {
                        throw new AnalysisRejectedException(
                                400,
                                "SOURCE_TARGET_REQUIRED",
                                "An existing server-side file requires a verified import target. Specify target or send the file as multipart upload.");
                    }
                    String name = source.getParameters() == null
                            ? null
                            : source.getParameters().stream()
                                    .filter(p -> "NAME".equals(p.getName()))
                                    .map(ParameterValueType::getValue)
                                    .findFirst()
                                    .orElse(null);
                    if (name == null) {
                        throw new IllegalArgumentException("Filename required.");
                    }
                    try (Dataset<File> file = storage.openOwned(name, owner);
                            FileInputStream input = new FileInputStream(file.getData())) {
                        copyBounded(input, snapshot);
                    } catch (NoSuchFileException missing) {
                        throw new ResponseStatusException(
                                HttpStatus.NOT_FOUND, "Source file missing or expired.");
                    }
                    displayName = name;
                    stage = true;
                } else {
                    if (source.getType() != DataSourceDefinitionType.TypeEnum.HTTP
                            && source.getType() != DataSourceDefinitionType.TypeEnum.INLINE
                            && source.getType() != DataSourceDefinitionType.TypeEnum.OGCAPI_FEATURES) {
                        throw new AnalysisRejectedException(
                                "Analysis does not support this data source. Import it without analysis. Analysis supports only FILE, INLINE, and approved HTTP/OGC targets.");
                    }
                    AbstractDataSourceRetriever<?> retriever = retrievers
                            .getDataSourceRetriever(source.getType().getValue())
                            .orElseThrow(() -> new IllegalArgumentException("No retriever registered for this source."));
                    Dataset<?> dataset = retriever.retrieveDataset(source);
                    Object data = dataset.getData();
                    if (data instanceof InputStream input) {
                        try (input) {
                            copyBounded(input, snapshot);
                        }
                    } else if (data instanceof String text) {
                        bytes = text.getBytes(StandardCharsets.UTF_8);
                        if (bytes.length > maxSourceSize.toBytes()) {
                            throw sizeLimit();
                        }
                        Files.write(snapshot, bytes);
                    } else {
                        throw new IllegalArgumentException("Unsupported source response.");
                    }
                    // Final imports use the same existing FILE retriever against the exact inspected bytes.
                    displayName = "source" + extension(definition.getMimeType());
                    stage = true;
                }
            }
            try (InputStream signature = Files.newInputStream(snapshot)) {
                byte[] magic = signature.readNBytes(4);
                if (Arrays.equals(magic, new byte[] {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0})) {
                    throw new AnalysisRejectedException(
                            400,
                            "XLS_NOT_SUPPORTED",
                            "XLS is not supported. Save the file as XLSX.");
                }
            }
            if (Files.size(snapshot) == 0) {
                throw new IllegalArgumentException("Source is empty.");
            }
            try (Document doc = inspector.inspect(snapshot, definition)) {
                AnalysisBudget.check();
                if (targetBound && "application/zip".equals(definition.getMimeType())) {
                    CrsCandidates.evaluate(doc, access.crsExtent(request.target));
                }
                String id = UUID.randomUUID().toString();
                if (stage && targetBound) {
                    String stagedName = storage.release(
                            new SnapshotFile(snapshot, displayName, definition.getMimeType()),
                            snapshotName(id, definition.getMimeType()),
                            owner);
                    source = new DataSourceDefinitionType()
                            .type(DataSourceDefinitionType.TypeEnum.FILE)
                            .parameters(List.of(
                                    new ParameterValueType().name("NAME").value(stagedName)));
                }
                doc.findings.add(AnalysisModels.finding(
                        "NOTE",
                        "SOURCE",
                        "SOURCE_SNAPSHOT",
                        targetBound
                                ? "Preview and final import use the same analyzed source bytes through a dedicated storage reference for this snapshot."
                                : "Analysis uses a protected temporary source snapshot. Upload to the existing import path occurs only after final validation passes.",
                        null,
                        "Unchanged source bytes"));
                Instant expires = clock.instant().plusSeconds(ttlSeconds);
                Map<String, Object> response = mapper.convertValue(doc, LinkedHashMap.class);
                response.put("analysisId", id);
                response.put("expiresAt", expires.toString());
                response.put("source", new Source(targetBound ? source : null, displayName));
                AnalysisBudget.check();
                sessions.put(
                        id,
                        new Session(owner, snapshot, definition.getMimeType(), displayName, request.target, expires));
                retained = true;
                return response;
            }
        } finally {
            if (!retained) {
                Files.deleteIfExists(snapshot);
            }
        }
    }

    public Preview preview(String owner, String id, PreviewRequest request) throws Exception {
        return calls.run(timeoutSeconds * 1000, maxSourceSize.toBytes(), () -> previewWork(owner, id, request));
    }

    private synchronized Preview previewWork(String owner, String id, PreviewRequest request) throws Exception {
        requireOwner(owner);
        expire();
        Session session = get(owner, id);
        if (request == null || request.converter == null || !session.mime.equals(request.converter.getMimeType())) {
            throw new IllegalArgumentException("The preview format must match the analysis source.");
        }
        Target target = request.target != null ? request.target : session.target;
        if (target == null) {
            throw new AnalysisRejectedException("Specify the import target for final validation.");
        }
        if (session.target != null && request.target != null && !session.target.equals(request.target)) {
            throw new AnalysisRejectedException(
                    "The target of an existing target-bound analysis cannot be changed.");
        }
        // Normalize the effective target into the fingerprint, including the bound target fallback.
        PreviewRequest checked = mapper.readValue(mapper.writeValueAsBytes(request), PreviewRequest.class);
        checked.target = target;
        List<Target> aggregationTargets = access.aggregationTargets(checked);
        access.requireWrite(target);
        for (Target aggregationTarget : aggregationTargets) {
            AnalysisBudget.check();
            access.requireWrite(aggregationTarget);
        }
        Reference reference = checked.indicatorPropertyMapping != null
                ? access.referenceWithGeometry(target)
                : access.reference(target);
        Map<String, Reference> aggregationReferences = new LinkedHashMap<>();
        for (Target aggregationTarget : aggregationTargets) {
            AnalysisBudget.check();
            aggregationReferences.put(aggregationTarget.spatialUnitId(), access.reference(aggregationTarget));
        }
        Preview result = previews.preview(
                id,
                session.path,
                checked,
                reference,
                session.target == null && "application/zip".equals(session.mime) ? access.crsExtent(target) : null,
                session.target == null,
                aggregationReferences,
                aggregationTargets);
        AnalysisBudget.check();
        if (result.findings.stream().noneMatch(finding -> "ERROR".equals(finding.severity()))) {
            String name = storage.release(
                    new SnapshotFile(session.path, session.filename, session.mime),
                    snapshotName(id, session.mime),
                    owner);
            result.source = new Source(
                    new DataSourceDefinitionType()
                            .type(DataSourceDefinitionType.TypeEnum.FILE)
                            .parameters(List.of(
                                    new ParameterValueType().name("NAME").value(name))),
                    session.filename);
        }
        return result;
    }

    public synchronized void delete(String owner, String id) throws IOException {
        requireOwner(owner);
        expire();
        Session session = get(owner, id);
        remove(id, session);
    }

    @Scheduled(fixedDelay = 60000)
    public synchronized void expire() {
        for (Map.Entry<String, AnalysisSessionService.Session> entry : new ArrayList<>(sessions.entrySet())) {
            if (!entry.getValue().expiresAt.isAfter(clock.instant())) {
                try {
                    remove(entry.getKey(), entry.getValue());
                } catch (IOException failure) {
                    throw new IllegalStateException("Could not remove the temporary analysis source.");
                }
            }
        }
    }

    private Session get(String owner, String id) {
        Session session = sessions.get(id);
        if (session == null || !session.owner.equals(owner)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Analysis session missing or expired.");
        }
        return session;
    }

    private void remove(String id, Session session) throws IOException {
        Files.deleteIfExists(session.path);
        sessions.remove(id);
    }

    private String extension(String mime) {
        return switch (mime) {
            case "text/csv" -> ".csv";
            case "application/excel-spreadsheet", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" ->
                ".xlsx";
            case "application/geo+json", "application/json" -> ".geojson";
            case "application/zip" -> ".zip";
            case "application/xml", "test/xml", "text/xml" -> ".xml";
            case "application/geopackage+sqlite3" -> ".gpkg";
            default ->
                throw new IllegalArgumentException(
                        "This format cannot be released as an unchanged import snapshot.");
        };
    }

    private String snapshotName(String id, String mime) {
        return "analysis-" + id + extension(mime);
    }

    private ConverterDefinitionType normalize(Request request) throws IOException {
        ConverterDefinitionType def =
                mapper.readValue(mapper.writeValueAsBytes(request.converter), ConverterDefinitionType.class);
        if (def.getParameters() == null) {
            def.setParameters(new ArrayList<>());
        } else {
            def.setParameters(new ArrayList<>(def.getParameters()));
        }
        if (request.encoding != null) {
            def.setEncoding(request.encoding);
            def.setEncodingMethod(ConverterDefinitionType.EncodingMethodEnum.MANUAL);
        }
        if (request.sheet != null) {
            setParameter(def, AbstractTableConverter.PARAM_WORKSHEET, request.sheet);
        }
        if (request.separator != null) {
            setParameter(def, "Trennzeichen", request.separator);
        }
        if (request.crs != null) {
            setParameter(def, "CRS", request.crs);
        }
        return def;
    }

    private void setParameter(ConverterDefinitionType def, String name, String value) {
        def.getParameters().removeIf(p -> name.equals(p.getName()));
        def.getParameters().add(new ParameterValueType().name(name).value(value));
    }

    private void copyBounded(InputStream input, Path path) throws IOException {
        try (OutputStream output = Files.newOutputStream(path)) {
            byte[] buffer = new byte[65536];
            long total = 0;
            int n;
            while ((n = input.read(buffer)) != -1) {
                AnalysisBudget.check();
                total += n;
                if (total > maxSourceSize.toBytes()) {
                    throw sizeLimit();
                }
                output.write(buffer, 0, n);
            }
        }
    }

    private ResponseStatusException sizeLimit() {
        return new ResponseStatusException(
                HttpStatus.PAYLOAD_TOO_LARGE, "The source exceeds the configured file size limit.");
    }

    private void requireOwner(String owner) {
        if (owner == null || owner.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sign-in required.");
        }
    }

    private record SnapshotFile(Path path, String filename, String contentType) implements MultipartFile {
        public String getName() {
            return "file";
        }

        public String getOriginalFilename() {
            return filename;
        }

        public String getContentType() {
            return contentType;
        }

        public boolean isEmpty() {
            return getSize() == 0;
        }

        public long getSize() {
            try {
                return Files.size(path);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        public byte[] getBytes() throws IOException {
            return Files.readAllBytes(path);
        }

        public InputStream getInputStream() throws IOException {
            return Files.newInputStream(path);
        }

        public void transferTo(File dest) throws IOException {
            Files.copy(path, dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
