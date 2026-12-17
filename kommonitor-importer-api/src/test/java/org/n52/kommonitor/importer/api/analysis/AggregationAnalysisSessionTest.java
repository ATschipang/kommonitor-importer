package org.n52.kommonitor.importer.api.analysis;

import static org.mockito.Mockito.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
import org.n52.kommonitor.importer.analysis.AnalysisModels;
import org.n52.kommonitor.importer.analysis.AnalysisModels.PreviewRequest;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Reference;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Request;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Target;
import org.n52.kommonitor.importer.analysis.AnalysisRejectedException;
import org.n52.kommonitor.importer.analysis.AnalysisTargetAccess;
import org.n52.kommonitor.importer.analysis.PreviewService;
import org.n52.kommonitor.importer.analysis.SourceInspector;
import org.n52.kommonitor.importer.converter.ConverterRepository;
import org.n52.kommonitor.importer.converter.TableConverter_indicator;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.io.datasource.DataSourceRetrieverRepository;
import org.n52.kommonitor.importer.io.datasource.FileRetriever;
import org.n52.kommonitor.importer.io.file.FileStorageService;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.AggregationType;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.IndicatorPUTInputType;
import org.n52.kommonitor.models.IndicatorPropertyMappingType;
import org.n52.kommonitor.models.ParameterValueType;
import org.n52.kommonitor.models.TimeseriesMappingType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

public class AggregationAnalysisSessionTest {

    @TempDir
    Path directory;

    private AnalysisSessionService sessions;
    private FileStorageService storage;
    private AnalysisTargetAccess access;
    private static final Target BASE = new Target("INDICATOR", "indicator", "base"),
            UPPER = new Target("INDICATOR", "indicator", "upper"),
            TOP = new Target("INDICATOR", "indicator", "top");
    private static final String CSV = "id;parent;top;date;value\n001;010;100;2024-12-31;2\n002;010;100;2024-12-31;4\n";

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
        GeometryHelper geometry = new GeometryHelper();
        geometry.afterPropertiesSet();
        ImportMonitor monitor = new ImportMonitor();
        TableConverter_indicator converter = new TableConverter_indicator(new FeatureDecoder(geometry, monitor));
        converter.afterPropertiesSet();
        ConverterRepository repo = mock(ConverterRepository.class);
        when(repo.getConverter(converter.getName())).thenReturn(Optional.of(converter));
        SourceInspector inspector = new SourceInspector(repo);
        access = mock(AnalysisTargetAccess.class);
        when(access.reference(any())).thenReturn(new Reference());
        when(access.aggregationTargets(any()))
                .thenAnswer(call -> PreviewService.aggregationTargets(call.getArgument(0), name -> name));
        when(access.referenceWithGeometry(BASE)).thenReturn(new Reference());
        sessions = new AnalysisSessionService(
                storage,
                mock(DataSourceRetrieverRepository.class),
                inspector,
                new PreviewService(
                        repo,
                        inspector,
                        monitor,
                        JsonMapper.builder()
                                .findAndAddModules()
                                .build()),
                JsonMapper.builder()
                        .findAndAddModules()
                        .build(),
                access);
        clearInvocations(storage, access);
    }

    private ConverterDefinitionType converter() {
        return new ConverterDefinitionType()
                .name("Tabelle_Zeitreihe_zu_Indikator")
                .mimeType("text/csv")
                .encoding("UTF-8")
                .encodingMethod(ConverterDefinitionType.EncodingMethodEnum.MANUAL)
                .parameters(List.of(
                        new ParameterValueType().name("Trennzeichen").value(";"),
                        new ParameterValueType().name("DateFormat").value("yyyy-MM-dd")));
    }

    private AggregationType aggregation(String unit, String key) {
        return new AggregationType()
                .aggregateFunction(AggregationType.AggregateFunctionEnum.SUM)
                .spatialReferenceKeyProperty(key)
                .indicatorPutBody(new IndicatorPUTInputType()
                        .applicableSpatialUnit(unit)
                        .ownerId("owner")
                        .permissions(List.of())
                        .isPublic(false));
    }

    private PreviewRequest preview() {
        PreviewRequest request = new PreviewRequest();
        request.converter = converter();
        request.target = BASE;
        request.indicatorPropertyMapping = new IndicatorPropertyMappingType()
                .spatialReferenceKeyProperty("id")
                .keepMissingOrNullValueIndicator(false)
                .timeseriesMappings(List.of(new TimeseriesMappingType()
                        .indicatorValueProperty("value")
                        .timestampProperty("date")));
        request.aggregations = List.of(aggregation("upper", "parent"), aggregation("top", "top"));
        return request;
    }

    private String analyze(boolean targetBound) throws Exception {
        Request request = new Request();
        request.converter = converter();
        if (targetBound) {
            request.target = BASE;
        }
        String id = (String) sessions.analyze(
                        "alice",
                        request,
                        new MockMultipartFile("file", "source.csv", "text/csv", CSV.getBytes(StandardCharsets.UTF_8)))
                .get("analysisId");
        return id;
    }

    @Test
    @DisplayName("Test checks every effective target before any reference read or staging")
    void testChecksEveryEffectiveTargetBeforeAnyReferenceReadOrStaging() throws Exception {
        String id = analyze(false);
        verifyNoInteractions(access);
        verify(storage, never()).release(any(), any(), any());
        AnalysisModels.Preview result = sessions.preview("alice", id, preview());
        InOrder order = inOrder(access);
        order.verify(access).requireWrite(BASE);
        order.verify(access).requireWrite(UPPER);
        order.verify(access).requireWrite(TOP);
        order.verify(access).referenceWithGeometry(BASE);
        order.verify(access).reference(UPPER);
        order.verify(access).reference(TOP);
        verify(access, times(1)).referenceWithGeometry(any());
        Assertions.assertEquals(2, result.aggregations.size());
        Assertions.assertNotNull(result.source);
        Dataset<File> stored = new FileRetriever(storage)
                .retrieveDataset(result.source.dataSource());
        Assertions.assertEquals(CSV, Files.readString(stored.getData().toPath()));
        Assertions.assertTrue(result.aggregations.stream()
                .allMatch(a -> a.findings.stream().anyMatch(f -> f.code().equals("NOT_CHECKABLE"))));
        sessions.delete("alice", id);
    }

    @Test
    @DisplayName("Test denied additional target prevents conversion references and snapshot release")
    void testDeniedAdditionalTargetPreventsConversionReferencesAndSnapshotRelease() throws Exception {
        String id = analyze(false);
        doThrow(new AnalysisRejectedException(403, "TARGET_FORBIDDEN", "denied"))
                .when(access)
                .requireWrite(TOP);
        Assertions.assertEquals(
                403,
                Assertions.assertThrows(AnalysisRejectedException.class, () -> sessions.preview("alice", id, preview()))
                        .getStatus());
        verify(access, never()).reference(any());
        verify(access, never()).referenceWithGeometry(any());
        verify(storage, never()).release(any(), any(), any());
        sessions.delete("alice", id);
    }

    @Test
    @DisplayName("Test missing target reference and invalid group key cannot stage source")
    void testMissingTargetReferenceAndInvalidGroupKeyCannotStageSource() throws Exception {
        String id = analyze(false);
        when(access.reference(UPPER)).thenThrow(new AnalysisRejectedException(422, "UNKNOWN_SPATIAL_UNIT", "missing"));
        Assertions.assertThrows(AnalysisRejectedException.class, () -> sessions.preview("alice", id, preview()));
        verify(storage, never()).release(any(), any(), any());
        doReturn(new Reference()).when(access).reference(UPPER);
        PreviewRequest request = preview();
        request.aggregations.get(0).spatialReferenceKeyProperty("absent");
        AnalysisModels.Preview result = sessions.preview("alice", id, request);
        Assertions.assertNull(result.source);
        Assertions.assertTrue(result.findings.stream().anyMatch(f -> f.code().equals("AGGREGATION_KEY_MISSING")));
        verify(storage, never()).release(any(), any(), any());
        sessions.delete("alice", id);
    }

    @Test
    @DisplayName("Test bound target fallback still checks every aggregation target")
    void testBoundTargetFallbackStillChecksEveryAggregationTarget() throws Exception {
        String id = analyze(true);
        clearInvocations(storage, access);
        PreviewRequest request = preview();
        request.target = null;
        AnalysisModels.Preview result = sessions.preview("alice", id, request);
        Assertions.assertNotNull(result.source);
        Assertions.assertEquals(
                BASE.resourceId(), result.aggregations.get(0).target.resourceId());
        verify(access).requireWrite(BASE);
        verify(access).requireWrite(UPPER);
        verify(access).requireWrite(TOP);
        Assertions.assertEquals(1, storage.getAll().size());
        sessions.delete("alice", id);
    }

    @Test
    @DisplayName("Test duplicate targets are rejected before access and unsuccessful aggregate cannot release source")
    void testDuplicateTargetsAreRejectedBeforeAccessAndUnsuccessfulAggregateCannotReleaseSource() throws Exception {
        String id = analyze(false);
        PreviewRequest request = preview();
        request.aggregations.get(1).getIndicatorPutBody().applicableSpatialUnit("upper");
        Assertions.assertThrows(AnalysisRejectedException.class, () -> sessions.preview("alice", id, request));
        verify(access, never()).requireWrite(any());
        verify(access, never()).reference(any());
        verify(storage, never()).release(any(), any(), any());
        Reference reference = new Reference();
        reference.keys = Set.of("does-not-match");
        when(access.reference(UPPER)).thenReturn(reference);
        AnalysisModels.Preview result = sessions.preview("alice", id, preview());
        Assertions.assertNull(result.source);
        Assertions.assertEquals(2, result.aggregations.size());
        Assertions.assertTrue(result.aggregations.get(0).findings.stream()
                .anyMatch(f -> f.code().equals("NO_ASSIGNABLE_KEY")));
        verify(storage, never()).release(any(), any(), any());
        sessions.delete("alice", id);
    }
}
