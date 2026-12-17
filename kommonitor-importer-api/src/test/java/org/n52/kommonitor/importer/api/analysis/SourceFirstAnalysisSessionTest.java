package org.n52.kommonitor.importer.api.analysis;

import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.net.ConnectException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.n52.kommonitor.importer.analysis.AnalysisModels;
import org.n52.kommonitor.importer.analysis.AnalysisModels.PreviewRequest;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Reference;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Request;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Source;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Target;
import org.n52.kommonitor.importer.analysis.AnalysisRejectedException;
import org.n52.kommonitor.importer.analysis.AnalysisTargetAccess;
import org.n52.kommonitor.importer.analysis.PreviewService;
import org.n52.kommonitor.importer.analysis.SourceInspector;
import org.n52.kommonitor.importer.api.AnalysisApiController;
import org.n52.kommonitor.importer.api.UploadApiController;
import org.n52.kommonitor.importer.converter.ConverterRepository;
import org.n52.kommonitor.importer.converter.ShapeConverter;
import org.n52.kommonitor.importer.converter.TableConverter_indicator;
import org.n52.kommonitor.importer.converter.WFSv1Converter;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.exceptions.DataSourceRetrieverException;
import org.n52.kommonitor.importer.io.datasource.APIFeaturesRetriever;
import org.n52.kommonitor.importer.io.datasource.DataSourceRetrieverRepository;
import org.n52.kommonitor.importer.io.datasource.FileRetriever;
import org.n52.kommonitor.importer.io.datasource.HttpRetriever;
import org.n52.kommonitor.importer.io.file.FileStorageService;
import org.n52.kommonitor.importer.io.http.HttpHelper;
import org.n52.kommonitor.importer.io.http.HttpSourcePolicy;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.DataSourceDefinitionType;
import org.n52.kommonitor.models.IndicatorPropertyMappingType;
import org.n52.kommonitor.models.ParameterValueType;
import org.n52.kommonitor.models.SpatialResourcePropertyMappingType;
import org.n52.kommonitor.models.TimeseriesMappingType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

public class SourceFirstAnalysisSessionTest {

    @TempDir
    Path directory;

    private FileStorageService storage;
    private AnalysisSessionService sessions;
    private AnalysisTargetAccess access;
    private DataSourceRetrieverRepository retrievers;
    private final ObjectMapper mapper =
            JsonMapper.builder().findAndAddModules().build();
    private final MutableClock clock = new MutableClock();
    private static final String CSV = "id;datum;wert\n001;2020-01-01;1\n";
    private static final Target TARGET = new Target("INDICATOR", "indicator", "spatial");

    static class MutableClock extends Clock {

        Instant now = Instant.parse("2026-11-12T10:00:00Z");

        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        public Clock withZone(ZoneId zone) {
            return this;
        }

        public Instant instant() {
            return now;
        }
    }

    @BeforeEach
    void authenticate() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setUserPrincipal(() -> "alice");
        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(request));
    }

    @AfterEach
    void clearPrincipal() {
        RequestContextHolder.resetRequestAttributes();
    }

    @BeforeEach
    void setup() throws Exception {
        storage = spy(new FileStorageService());
        storage.setOwnerScopedUploads(true);
        storage.setFileStorageLocation(directory.toString());
        storage.afterPropertiesSet();
        retrievers = mock(DataSourceRetrieverRepository.class);
        ConverterRepository converters = mock(ConverterRepository.class);
        GeometryHelper geometry = new GeometryHelper();
        geometry.afterPropertiesSet();
        ImportMonitor monitor = new ImportMonitor();
        FeatureDecoder decoder = new FeatureDecoder(geometry, monitor);
        TableConverter_indicator converter = new TableConverter_indicator(decoder);
        converter.afterPropertiesSet();
        when(converters.getConverter(converter.getName())).thenReturn(Optional.of(converter));
        ShapeConverter shape = new ShapeConverter(decoder);
        shape.afterPropertiesSet();
        when(converters.getConverter(shape.getName())).thenReturn(Optional.of(shape));
        WFSv1Converter wfs = new WFSv1Converter(decoder);
        wfs.afterPropertiesSet();
        when(converters.getConverter(wfs.getName())).thenReturn(Optional.of(wfs));
        SourceInspector inspector = new SourceInspector(converters);
        access = mock(AnalysisTargetAccess.class);
        when(access.reference(any())).thenReturn(new Reference());
        when(access.referenceWithGeometry(any())).thenReturn(new Reference());
        sessions = new AnalysisSessionService(
                storage,
                retrievers,
                inspector,
                new PreviewService(converters, inspector, monitor, mapper),
                mapper,
                clock,
                access);
        clearInvocations(storage, access);
    }

    private Request request() {
        Request request = new Request();
        request.converter = new ConverterDefinitionType()
                .name("Tabelle_Zeitreihe_zu_Indikator")
                .mimeType("text/csv")
                .encoding("UTF-8")
                .encodingMethod(ConverterDefinitionType.EncodingMethodEnum.MANUAL)
                .parameters(new ArrayList<>(List.of(
                        new ParameterValueType().name("Trennzeichen").value(";"),
                        new ParameterValueType().name("DateFormat").value("yyyy-MM-dd"))));
        return request;
    }

    private PreviewRequest preview(Target target) {
        PreviewRequest preview = new PreviewRequest();
        preview.target = target;
        preview.converter = request().converter;
        preview.indicatorPropertyMapping = new IndicatorPropertyMappingType()
                .spatialReferenceKeyProperty("id")
                .keepMissingOrNullValueIndicator(false)
                .timeseriesMappings(List.of(new TimeseriesMappingType()
                        .indicatorValueProperty("wert")
                        .timestampProperty("datum")));
        return preview;
    }

    private Map<String, Object> analyze() throws Exception {
        return sessions.analyze(
                "alice",
                request(),
                new MockMultipartFile("file", "source.csv", "text/csv", CSV.getBytes(StandardCharsets.UTF_8)));
    }

    private String id(Map<String, Object> response) {
        return (String) response.get("analysisId");
    }

    @Test
    @DisplayName("Test distinguishes failed WFS retrieval from an unsuitable response")
    void testDistinguishesFailedWfsRetrievalFromAnUnsuitableResponse() throws Exception {
        Request request = new Request();
        request.converter = new ConverterDefinitionType()
                .name("WFS_v1")
                .mimeType("application/xml")
                .schema("http://schemas.opengis.net/wfs/1.1.0/wfs.xsd");
        request.dataSource = new DataSourceDefinitionType()
                .type(DataSourceDefinitionType.TypeEnum.HTTP)
                .parameters(List.of(new ParameterValueType().name("URL").value("https://example.invalid/wfs")));
        HttpHelper httpHelper = mock(HttpHelper.class);
        HttpRetriever retriever = new HttpRetriever();
        ReflectionTestUtils.setField(retriever, "httpHelper", httpHelper);
        when(retrievers.getDataSourceRetriever("HTTP")).thenReturn(Optional.of(retriever));
        when(httpHelper.executeHttpGetRequest(anyString()))
                .thenThrow(new ConnectException("synthetic transport detail"))
                .thenReturn("<html><body>unexpected response</body></html>".getBytes(StandardCharsets.UTF_8));

        assertDistinctWebSourceFailures(request);
    }

    @Test
    @DisplayName("Test distinguishes failed OGC retrieval from an unsuitable response")
    void testDistinguishesFailedOgcRetrievalFromAnUnsuitableResponse() throws Exception {
        Request request = new Request();
        request.converter =
                new ConverterDefinitionType().name("OGC API - Features").mimeType("application/geo+json");
        request.dataSource = new DataSourceDefinitionType()
                .type(DataSourceDefinitionType.TypeEnum.OGCAPI_FEATURES)
                .parameters(List.of(
                        new ParameterValueType().name("url").value("https://example.invalid/collections/areas"),
                        new ParameterValueType().name("bboxType").value("literal"),
                        new ParameterValueType().name("bbox").value("6,50,8,52")));
        HttpHelper httpHelper = mock(HttpHelper.class);
        when(retrievers.getDataSourceRetriever("OGCAPI_FEATURES"))
                .thenReturn(Optional.of(new APIFeaturesRetriever(httpHelper)));
        when(httpHelper.executeHttpGetRequest(
                        any(HttpGet.class),
                        any(HttpSourcePolicy.RequestBudget.class)))
                .thenThrow(new ConnectException("synthetic transport detail"))
                .thenReturn("<html><body>unexpected response</body></html>".getBytes(StandardCharsets.UTF_8));

        assertDistinctWebSourceFailures(request);
    }

    private void assertDistinctWebSourceFailures(Request request) {
        AnalysisApiController controller = new AnalysisApiController(sessions);
        ResponseEntity<Map<String, Object>> transport = controller.failure(
                Assertions.assertThrows(Exception.class, () -> sessions.analyze("alice", request, null)));
        ResponseEntity<Map<String, Object>> content = controller.failure(
                Assertions.assertThrows(Exception.class, () -> sessions.analyze("alice", request, null)));
        Assertions.assertEquals(400, transport.getStatusCode().value());
        Assertions.assertEquals(400, content.getStatusCode().value());
        Assertions.assertEquals("WEB_SOURCE_FETCH_FAILED", transport.getBody().get("code"));
        Assertions.assertNotEquals("WEB_SOURCE_FETCH_FAILED", content.getBody().get("code"));
        Assertions.assertFalse(transport.getBody().toString().contains("synthetic transport detail"));
        verifyNoInteractions(storage, access);
    }

    @Test
    @DisplayName("Test WFS analysis over HTTP maps and releases the same snapshot for final import")
    void testWfsHttpAnalysisMapsAndReleasesSnapshotForFinalImport() throws Exception {
        byte[] bytes;
        try (InputStream input = getClass().getResourceAsStream("/sample-wfs11-utm.gml")) {
            bytes = input.readAllBytes();
        }
        Request request = new Request();
        request.converter = new ConverterDefinitionType()
                .name("WFS_v1")
                .mimeType("application/xml")
                .encoding("UTF-8")
                .encodingMethod(ConverterDefinitionType.EncodingMethodEnum.MANUAL)
                .schema("http://schemas.opengis.net/wfs/1.1.0/wfs.xsd")
                .parameters(new ArrayList<>(
                        List.of(new ParameterValueType().name("CRS").value("EPSG:25832"))));
        request.dataSource = new DataSourceDefinitionType()
                .type(DataSourceDefinitionType.TypeEnum.HTTP)
                .parameters(
                        List.of(
                                new ParameterValueType()
                                        .name("URL")
                                        .value(
                                                "https://sample.example/wfs?service=WFS&version=1.1.0&request=GetFeature&typeName=sp%3ATestgebiet&maxFeatures=3")));
        HttpRetriever http = mock(HttpRetriever.class);
        when(retrievers.getDataSourceRetriever("HTTP")).thenReturn(Optional.of(http));
        when(http.retrieveDataset(request.dataSource))
                .thenAnswer(i -> new Dataset<>(new ByteArrayInputStream(bytes)));
        Map<String, Object> response = sessions.analyze("alice", request, null);
        Assertions.assertEquals(
                3, mapper.valueToTree(response).path("sampleRows").size());
        verifyNoInteractions(access);
        PreviewRequest preview = new PreviewRequest();
        preview.target = new Target("GEORESOURCE", "sample-wfs", null);
        preview.converter = request.converter;
        preview.spatialPropertyMapping = new SpatialResourcePropertyMappingType()
                .identifierProperty("planid")
                .nameProperty("name")
                .keepAttributes(true)
                .keepMissingOrNullValueAttributes(false);
        AnalysisModels.Preview result = sessions.preview("alice", id(response), preview);
        Assertions.assertEquals(3, result.rows.size());
        Assertions.assertEquals(3, result.checkedRows);
        Assertions.assertTrue(
                result.findings.stream().noneMatch(f -> f.severity().equals("ERROR")),
                () -> result.findings.toString());
        Assertions.assertNotNull(result.source);
        Assertions.assertEquals(
                DataSourceDefinitionType.TypeEnum.FILE,
                result.source.dataSource().getType());
        Assertions.assertDoesNotThrow(() -> mapper.writeValueAsString(result));
        Path file = new FileRetriever(storage)
                .retrieveDataset(result.source.dataSource())
                .getData()
                .toPath();
        Assertions.assertArrayEquals(bytes, Files.readAllBytes(file));
        AnalysisModels.Preview repeated = sessions.preview("alice", id(response), preview);
        Assertions.assertEquals(result.configurationFingerprint, repeated.configurationFingerprint);
        Assertions.assertEquals(result.source, repeated.source);
        verify(http, times(1)).retrieveDataset(request.dataSource);
        sessions.delete("alice", id(response));
        Assertions.assertArrayEquals(bytes, Files.readAllBytes(file));
    }

    @Test
    @DisplayName("Test released source is only listed and consumed by its owner even after session delete")
    void testReleasedSourceIsOnlyListedAndConsumedByItsOwnerEvenAfterSessionDelete() throws Exception {
        String session = id(analyze());
        DataSourceDefinitionType source =
                sessions.preview("alice", session, preview(TARGET)).source.dataSource();
        String name = source.getParameters().get(0).getValue();
        sessions.delete("alice", session);
        UploadApiController uploads = new UploadApiController(
                mapper, new MockHttpServletRequest());
        ReflectionTestUtils.setField(uploads, "storageService", storage);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(uploads)
                .build();
        MockHttpServletRequestBuilder list =
                MockMvcRequestBuilders.get("/importer/upload");
        mvc.perform(list.principal(() -> "alice"))
                .andExpect(MockMvcResultMatchers.jsonPath("$[0].name")
                        .value(name));
        mvc.perform(list.principal(() -> "bob"))
                .andExpect(MockMvcResultMatchers.jsonPath("$")
                        .isEmpty());
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setUserPrincipal(() -> "bob");
        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(request));
        FileRetriever retriever = new FileRetriever(storage);
        DataSourceRetrieverException denied = Assertions.assertThrows(
                DataSourceRetrieverException.class,
                () -> retriever.retrieveDataset(source));
        Assertions.assertEquals("No stored file with name: " + name, denied.getMessage());
        Assertions.assertThrows(NoSuchFileException.class, () -> storage.delete(name));
        Request bound = request();
        bound.target = TARGET;
        bound.dataSource = source;
        Assertions.assertEquals(
                404,
                Assertions.assertThrows(ResponseStatusException.class, () -> sessions.analyze("bob", bound, null))
                        .getStatusCode()
                        .value());
        authenticate();
        try (Dataset<File> file = retriever.retrieveDataset(source)) {
            Assertions.assertEquals(CSV, Files.readString(file.getData().toPath()));
        }
    }

    @Test
    @DisplayName("Test global release quota distinguishes both release paths and allows preview retry")
    void testGlobalReleaseQuotaDistinguishesBothReleasePathsAndAllowsPreviewRetry() throws Exception {
        storage.setMaxReleasedFiles(1);
        String first = id(analyze());
        Source released = sessions.preview("alice", first, preview(TARGET)).source;
        sessions.delete("alice", first);
        String second = id(analyze());
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new AnalysisApiController(sessions))
                .build();
        ResultMatcher expected = content()
                .json(
                        """
                {"code":"RELEASE_QUOTA_EXCEEDED","message":"Release quota reached. Try again after released files expire."}
                """,
                        JsonCompareMode.STRICT);
        mvc.perform(post("/importer/analysis/{id}/preview", second)
                        .principal(() -> "alice")
                        .contentType("application/json")
                        .content(mapper.writeValueAsBytes(preview(TARGET))))
                .andExpect(status().isTooManyRequests())
                .andExpect(expected);

        Request bound = request();
        bound.target = TARGET;
        mvc.perform(multipart("/importer/analysis")
                        .principal(() -> "alice")
                        .file(new MockMultipartFile("request", "", "application/json", mapper.writeValueAsBytes(bound)))
                        .file(new MockMultipartFile(
                                "file", "table.csv", "text/csv", CSV.getBytes(StandardCharsets.UTF_8))))
                .andExpect(status().isTooManyRequests())
                .andExpect(expected);
        storage.deleteOwned(released.dataSource().getParameters().get(0).getValue(), "alice");
        Assertions.assertNotNull(sessions.preview("alice", second, preview(TARGET)).source);
    }

    @Test
    @DisplayName("Test same named uploads keep their own bytes until file retrieval")
    void testSameNamedUploadsKeepTheirOwnBytesUntilFileRetrieval() throws Exception {
        assertSnapshotIsolation(false, false);
    }

    @Test
    @DisplayName("Test HTTP sources keep their own bytes until file retrieval")
    void testHttpSourcesKeepTheirOwnBytesUntilFileRetrieval() throws Exception {
        assertSnapshotIsolation(false, true);
    }

    @Test
    @DisplayName("Test target bound same named uploads keep their own bytes until file retrieval")
    void testTargetBoundSameNamedUploadsKeepTheirOwnBytesUntilFileRetrieval() throws Exception {
        assertSnapshotIsolation(true, false);
    }

    @Test
    @DisplayName("Test target bound HTTP sources keep their own bytes until file retrieval")
    void testTargetBoundHttpSourcesKeepTheirOwnBytesUntilFileRetrieval() throws Exception {
        assertSnapshotIsolation(true, true);
    }

    private void assertSnapshotIsolation(boolean targetBound, boolean http) throws Exception {
        String other = "id;datum;wert\n002;2021-02-03;99\n";
        Request firstRequest = request();
        Request secondRequest = request();
        if (targetBound) {
            firstRequest.target = TARGET;
            secondRequest.target = TARGET;
        }
        Map<String, Object> firstAnalysis, secondAnalysis;
        if (http) {
            firstRequest.dataSource = new DataSourceDefinitionType()
                    .type(DataSourceDefinitionType.TypeEnum.HTTP)
                    .parameters(List.of(new ParameterValueType().name("URL").value("https://first.invalid/data.csv")));
            secondRequest.dataSource = new DataSourceDefinitionType()
                    .type(DataSourceDefinitionType.TypeEnum.HTTP)
                    .parameters(List.of(new ParameterValueType().name("URL").value("https://second.invalid/data.csv")));
            HttpRetriever httpRetriever = mock(HttpRetriever.class);
            when(retrievers.getDataSourceRetriever("HTTP")).thenReturn(Optional.of(httpRetriever));
            when(httpRetriever.retrieveDataset(firstRequest.dataSource))
                    .thenAnswer(
                            i -> new Dataset<>(new ByteArrayInputStream(CSV.getBytes(StandardCharsets.UTF_8))));
            when(httpRetriever.retrieveDataset(secondRequest.dataSource))
                    .thenAnswer(i ->
                            new Dataset<>(new ByteArrayInputStream(other.getBytes(StandardCharsets.UTF_8))));
            firstAnalysis = sessions.analyze("alice", firstRequest, null);
            secondAnalysis = sessions.analyze("alice", secondRequest, null);
        } else {
            firstAnalysis = sessions.analyze(
                    "alice",
                    firstRequest,
                    new MockMultipartFile("file", "source.csv", "text/csv", CSV.getBytes(StandardCharsets.UTF_8)));
            secondAnalysis = sessions.analyze(
                    "alice",
                    secondRequest,
                    new MockMultipartFile("file", "source.csv", "text/csv", other.getBytes(StandardCharsets.UTF_8)));
        }
        Assertions.assertEquals(
                "001",
                mapper.valueToTree(firstAnalysis)
                        .path("sampleRows")
                        .get(0)
                        .path("values")
                        .path("id")
                        .asText());
        Assertions.assertEquals(
                "002",
                mapper.valueToTree(secondAnalysis)
                        .path("sampleRows")
                        .get(0)
                        .path("values")
                        .path("id")
                        .asText());
        AnalysisModels.Preview first = sessions.preview("alice", id(firstAnalysis), preview(TARGET));
        AnalysisModels.Preview second = sessions.preview("alice", id(secondAnalysis), preview(TARGET));
        Assertions.assertNotNull(first.source);
        Assertions.assertNotNull(second.source);
        Assertions.assertEquals("source.csv", first.source.filename());
        Assertions.assertEquals(first.source.filename(), second.source.filename());
        Assertions.assertNotEquals(first.configurationFingerprint, second.configurationFingerprint);
        Assertions.assertTrue(mapper.valueToTree(first).path("rows").toString().contains("001"));
        Assertions.assertTrue(mapper.valueToTree(second).path("rows").toString().contains("002"));
        // Exercise the actual downstream FILE retriever after BOTH previews released their source.
        FileRetriever fileRetriever = new FileRetriever(storage);
        Assertions.assertEquals(
                CSV,
                Files.readString(fileRetriever
                        .retrieveDataset(first.source.dataSource())
                        .getData()
                        .toPath()));
        Assertions.assertEquals(
                other,
                Files.readString(fileRetriever
                        .retrieveDataset(second.source.dataSource())
                        .getData()
                        .toPath()));
        Assertions.assertNotEquals(first.source.dataSource(), second.source.dataSource());
        AnalysisModels.Preview repeated = sessions.preview("alice", id(firstAnalysis), preview(TARGET));
        Assertions.assertEquals(first.source.dataSource(), repeated.source.dataSource());
        Assertions.assertEquals(first.configurationFingerprint, repeated.configurationFingerprint);
        sessions.delete("alice", id(firstAnalysis));
        sessions.delete("alice", id(secondAnalysis));
        // Deleting the temporary analysis must preserve released files for the existing import lifecycle.
        Assertions.assertEquals(
                CSV,
                Files.readString(fileRetriever
                        .retrieveDataset(first.source.dataSource())
                        .getData()
                        .toPath()));
        Assertions.assertEquals(
                other,
                Files.readString(fileRetriever
                        .retrieveDataset(second.source.dataSource())
                        .getData()
                        .toPath()));
    }

    @Test
    @DisplayName("Test own upload is inspected without target lookup or early staging")
    void testOwnUploadIsInspectedWithoutTargetLookupOrEarlyStaging() throws Exception {
        Map<String, Object> response = analyze();
        Source source = (Source) response.get("source");
        Assertions.assertEquals("source.csv", source.filename());
        Assertions.assertNull(source.dataSource());
        Assertions.assertEquals(0, storage.getAll().size());
        verifyNoInteractions(access);
        verify(storage, never()).release(any(), any(), any());
        Assertions.assertNotNull(response.get("structures"));
        sessions.delete("alice", id(response));
    }

    @Test
    @DisplayName("Test source only cannot read unowned stored file")
    void testSourceOnlyCannotReadUnownedStoredFile() throws Exception {
        Files.writeString(directory.resolve("other.csv"), CSV);
        Request request = request();
        request.dataSource = new DataSourceDefinitionType()
                .type(DataSourceDefinitionType.TypeEnum.FILE)
                .parameters(List.of(new ParameterValueType().name("NAME").value("other.csv")));
        Assertions.assertEquals(
                400,
                Assertions.assertThrows(AnalysisRejectedException.class, () -> sessions.analyze("alice", request, null))
                        .getStatus());
        verify(storage, never()).openOwned(any(), any());
        verifyNoInteractions(access);
    }

    @Test
    @DisplayName("Test final target and permission are required before staging")
    void testFinalTargetAndPermissionAreRequiredBeforeStaging() throws Exception {
        String id = id(analyze());
        Assertions.assertEquals(
                400,
                Assertions.assertThrows(
                                AnalysisRejectedException.class, () -> sessions.preview("alice", id, preview(null)))
                        .getStatus());
        doThrow(new AnalysisRejectedException(403, "TARGET_FORBIDDEN", "Not writable"))
                .when(access)
                .requireWrite(TARGET);
        Assertions.assertEquals(
                403,
                Assertions.assertThrows(
                                AnalysisRejectedException.class, () -> sessions.preview("alice", id, preview(TARGET)))
                        .getStatus());
        verify(storage, never()).release(any(), any(), any());
        verify(access, never()).reference(any());
        verify(access, never()).referenceWithGeometry(any());
        sessions.delete("alice", id);
    }

    @Test
    @DisplayName("Test successful final preview stages snapshot and allows target change without reanalysis")
    void testSuccessfulFinalPreviewStagesSnapshotAndAllowsTargetChangeWithoutReanalysis() throws Exception {
        String id = id(analyze());
        storage.store(
                new MockMultipartFile(
                        "file", "source.csv", "text/csv", "existing bytes stay until final check".getBytes()),
                null);
        AnalysisModels.Preview first = sessions.preview("alice", id, preview(TARGET));
        Assertions.assertTrue(
                first.findings.stream().noneMatch(f -> f.severity().equals("ERROR")));
        Assertions.assertNotNull(first.source);
        Assertions.assertEquals("source.csv", first.source.filename());
        Assertions.assertEquals(
                DataSourceDefinitionType.TypeEnum.FILE,
                first.source.dataSource().getType());
        Assertions.assertEquals(
                "existing bytes stay until final check",
                Files.readString(storage.get("source.csv").toPath()));
        Assertions.assertEquals(
                CSV,
                Files.readString(new FileRetriever(storage)
                        .retrieveDataset(first.source.dataSource())
                        .getData()
                        .toPath()));
        Target secondTarget = new Target("INDICATOR", "other-indicator", "other-spatial");
        AnalysisModels.Preview second = sessions.preview("alice", id, preview(secondTarget));
        Assertions.assertEquals(first.source.dataSource(), second.source.dataSource());
        Assertions.assertEquals(2, storage.getAll().size());
        Assertions.assertNotEquals(first.configurationFingerprint, second.configurationFingerprint);
        verify(access).requireWrite(TARGET);
        verify(access).requireWrite(secondTarget);
        verify(access).referenceWithGeometry(TARGET);
        verify(access).referenceWithGeometry(secondTarget);
        sessions.delete("alice", id);
    }

    @Test
    @DisplayName("Test blocking preview does not stage any upload")
    void testBlockingPreviewDoesNotStageAnyUpload() throws Exception {
        String id = id(analyze());
        PreviewRequest request = preview(TARGET);
        request.indicatorPropertyMapping.spatialReferenceKeyProperty("missing");
        AnalysisModels.Preview result = sessions.preview("alice", id, request);
        Assertions.assertTrue(
                result.findings.stream().anyMatch(f -> f.severity().equals("ERROR")));
        Assertions.assertNull(result.source);
        verify(storage, never()).release(any(), any(), any());
        sessions.delete("alice", id);
    }

    @Test
    @DisplayName("Test source session is owner bound and authentication remains required")
    void testSourceSessionIsOwnerBoundAndAuthenticationRemainsRequired() throws Exception {
        String id = id(analyze());
        Assertions.assertEquals(
                404,
                Assertions.assertThrows(
                                ResponseStatusException.class, () -> sessions.preview("bob", id, preview(TARGET)))
                        .getStatusCode()
                        .value());
        Assertions.assertEquals(
                401,
                Assertions.assertThrows(
                                ResponseStatusException.class,
                                () -> sessions.analyze(
                                        "",
                                        request(),
                                        new MockMultipartFile("file", CSV.getBytes(StandardCharsets.UTF_8))))
                        .getStatusCode()
                        .value());
        verifyNoInteractions(access);
        verify(storage, never()).release(any(), any(), any());
        sessions.delete("alice", id);
    }

    @Test
    @DisplayName("Test source only still enforces admission and expiry")
    void testSourceOnlyStillEnforcesAdmissionAndExpiry() throws Exception {
        String first = id(analyze()), second = id(analyze());
        MockMultipartFile excess =
                spy(new MockMultipartFile("file", "excess.csv", "text/csv", CSV.getBytes(StandardCharsets.UTF_8)));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new AnalysisApiController(sessions))
                .build();
        mvc.perform(multipart("/importer/analysis")
                        .principal(() -> "alice")
                        .file(new MockMultipartFile(
                                "request", "", "application/json", mapper.writeValueAsBytes(request())))
                        .file(excess))
                .andExpect(status().isTooManyRequests())
                .andExpect(content()
                        .json(
                                """
                        {"code":"ANALYSIS_REJECTED","message":"Analysis session limit reached. Close old sessions."}
                        """,
                                JsonCompareMode.STRICT));
        verify(excess, never()).getInputStream();
        verify(storage, never()).release(any(), any(), any());
        clock.now = clock.now.plusSeconds(901);
        sessions.expire();
        Assertions.assertEquals(
                404,
                Assertions.assertThrows(
                                ResponseStatusException.class, () -> sessions.preview("alice", first, preview(TARGET)))
                        .getStatusCode()
                        .value());
        Assertions.assertEquals(
                404,
                Assertions.assertThrows(ResponseStatusException.class, () -> sessions.delete("alice", second))
                        .getStatusCode()
                        .value());
        verifyNoInteractions(access);
    }

    @Test
    @DisplayName("Test target CRS plausibility is deferred until final preview")
    void testTargetCrsPlausibilityIsDeferredUntilFinalPreview() throws Exception {
        Request request = request();
        request.converter = new ConverterDefinitionType()
                .name("Shapefile (ZIP-Ordner mit .shp, .dbf, .prj)")
                .mimeType("application/zip")
                .encoding("UTF-8")
                .encodingMethod(ConverterDefinitionType.EncodingMethodEnum.MANUAL)
                .parameters(new ArrayList<>(
                        List.of(new ParameterValueType().name("CRS").value("EPSG:25832"))));
        byte[] bytes;
        try (InputStream input = getClass().getResourceAsStream("/shape-utm32.zip")) {
            bytes = input.readAllBytes();
        }
        Map<String, Object> response = sessions.analyze(
                "alice", request, new MockMultipartFile("file", "shape.zip", "application/zip", bytes));
        Assertions.assertFalse(
                mapper.valueToTree(response).path("findings").toString().contains("CRS_CANDIDATE"));
        verifyNoInteractions(access);
        Target target = new Target("SPATIAL_UNIT", "unit", null);
        when(access.crsExtent(target)).thenReturn(new double[] {0, 0, 1, 1});
        PreviewRequest preview = new PreviewRequest();
        preview.target = target;
        preview.converter = request.converter;
        preview.spatialPropertyMapping = new SpatialResourcePropertyMappingType()
                .identifierProperty("gebiet")
                .nameProperty("gebiet")
                .keepAttributes(false)
                .keepMissingOrNullValueAttributes(false);
        AnalysisModels.Preview result = sessions.preview("alice", id(response), preview);
        Assertions.assertTrue(result.findings.stream().anyMatch(f -> f.code().equals("CRS_CANDIDATE")));
        verify(access).crsExtent(target);
        sessions.delete("alice", id(response));
    }

    @Test
    @DisplayName("Test target bound session uses its target and rejects an explicit different target")
    void testTargetBoundSessionUsesItsTargetAndRejectsAnExplicitDifferentTarget() throws Exception {
        Request request = request();
        request.target = TARGET;
        Map<String, Object> response = sessions.analyze(
                "alice",
                request,
                new MockMultipartFile("file", "bound.csv", "text/csv", CSV.getBytes(StandardCharsets.UTF_8)));
        Assertions.assertNotNull(((Source) response.get("source")).dataSource());
        AnalysisModels.Preview result = sessions.preview("alice", id(response), preview(null));
        Assertions.assertNotNull(result.source);
        verify(access, times(2)).requireWrite(TARGET);
        Target other = new Target("INDICATOR", "other", "spatial");
        Assertions.assertEquals(
                400,
                Assertions.assertThrows(
                                AnalysisRejectedException.class,
                                () -> sessions.preview("alice", id(response), preview(other)))
                        .getStatus());
        verify(access, never()).requireWrite(other);
        sessions.delete("alice", id(response));
    }
}
