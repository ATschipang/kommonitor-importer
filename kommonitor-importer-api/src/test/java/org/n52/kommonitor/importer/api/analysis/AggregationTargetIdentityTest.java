package org.n52.kommonitor.importer.api.analysis;

import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.n52.kommonitor.datamanagement.api.client.GeoresourcesApi;
import org.n52.kommonitor.datamanagement.api.client.IndicatorsApi;
import org.n52.kommonitor.datamanagement.api.client.SpatialUnitsApi;
import org.n52.kommonitor.importer.analysis.AnalysisModels;
import org.n52.kommonitor.importer.analysis.AnalysisModels.PreviewRequest;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Request;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Target;
import org.n52.kommonitor.importer.analysis.AnalysisRejectedException;
import org.n52.kommonitor.importer.analysis.AnalysisTargetAccess;
import org.n52.kommonitor.importer.analysis.PreviewService;
import org.n52.kommonitor.importer.analysis.SourceInspector;
import org.n52.kommonitor.importer.converter.ConverterRepository;
import org.n52.kommonitor.importer.converter.TableConverter_indicator;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.io.datasource.DataSourceRetrieverRepository;
import org.n52.kommonitor.importer.io.file.FileStorageService;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.AggregationType;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.IndicatorOverviewType;
import org.n52.kommonitor.models.IndicatorPUTInputType;
import org.n52.kommonitor.models.IndicatorPropertyMappingType;
import org.n52.kommonitor.models.ParameterValueType;
import org.n52.kommonitor.models.PermissionLevelType;
import org.n52.kommonitor.models.SpatialUnitOverviewType;
import org.n52.kommonitor.models.TimeseriesMappingType;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

public class AggregationTargetIdentityTest {

    @TempDir
    Path directory;

    private SpatialUnitsApi units;
    private AnalysisTargetAccess access;
    private AnalysisSessionService sessions;
    private FileStorageService storage;
    private final ObjectMapper mapper =
            JsonMapper.builder().findAndAddModules().build();
    private static final Target BASE = new Target("INDICATOR", "indicator", "source-id");
    private static final String CSV =
            "id;district;city;date;value\n001;010;100;2024-12-31;2\n002;010;100;2024-12-31;4\n";

    @BeforeEach
    void setup() throws Exception {
        units = mock(SpatialUnitsApi.class);
        IndicatorsApi indicators = mock(IndicatorsApi.class);
        when(indicators.getIndicatorById("indicator"))
                .thenReturn(new IndicatorOverviewType()
                        .userPermissions(List.of(PermissionLevelType.EDITOR))
                        .applicableSpatialUnits(List.of()));
        when(units.getSpatialUnits())
                .thenReturn(List.of(
                        unit("source-id", "Source areas"), unit("target-a", "Districts"), unit("target-b", "Cities")));
        when(units.getAllSpatialUnitFeaturesById(anyString(), isNull())).thenAnswer(call -> {
            String id = call.getArgument(0);
            String[] keys =
                    switch (id) {
                        case "source-id" -> new String[] {"001", "002"};
                        case "target-a" -> new String[] {"010"};
                        case "target-b" -> new String[] {"100"};
                        default -> throw new AssertionError("Wrong spatial-unit reference query: " + id);
                    };
            return mapper.writeValueAsBytes(Map.of(
                    "type",
                    "FeatureCollection",
                    "features",
                    Arrays.stream(keys)
                            .map(k -> Map.of("properties", Map.of("ID", k)))
                            .toList()));
        });
        access = spy(new AnalysisTargetAccess(indicators, units, mock(GeoresourcesApi.class), mapper));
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
        sessions = new AnalysisSessionService(
                storage,
                mock(DataSourceRetrieverRepository.class),
                inspector,
                new PreviewService(repo, inspector, monitor, mapper),
                mapper,
                access);
        clearInvocations(storage, access);
    }

    private SpatialUnitOverviewType unit(String id, String name) {
        return new SpatialUnitOverviewType().spatialUnitId(id).spatialUnitLevel(name);
    }

    private PreviewRequest request() {
        PreviewRequest request = new PreviewRequest();
        request.target = BASE;
        request.converter = new ConverterDefinitionType()
                .name("Tabelle_Zeitreihe_zu_Indikator")
                .mimeType("text/csv")
                .encoding("UTF-8")
                .encodingMethod(ConverterDefinitionType.EncodingMethodEnum.MANUAL)
                .parameters(List.of(
                        new ParameterValueType().name("Trennzeichen").value(";"),
                        new ParameterValueType().name("DateFormat").value("yyyy-MM-dd")));
        request.indicatorPropertyMapping = new IndicatorPropertyMappingType()
                .spatialReferenceKeyProperty("id")
                .keepMissingOrNullValueIndicator(false)
                .timeseriesMappings(List.of(new TimeseriesMappingType()
                        .indicatorValueProperty("value")
                        .timestampProperty("date")));
        request.aggregations = List.of(aggregation("Districts", "district"), aggregation("Cities", "city"));
        return request;
    }

    private AggregationType aggregation(String name, String key) {
        return new AggregationType()
                .aggregateFunction(AggregationType.AggregateFunctionEnum.SUM)
                .spatialReferenceKeyProperty(key)
                .indicatorPutBody(new IndicatorPUTInputType()
                        .applicableSpatialUnit(name)
                        .ownerId("owner")
                        .permissions(List.of())
                        .isPublic(false));
    }

    private String analyze(boolean targetBound) throws Exception {
        Request request = new Request();
        request.converter = request().converter;
        if (targetBound) {
            request.target = BASE;
        }
        return (String) sessions.analyze(
                        "alice",
                        request,
                        new MockMultipartFile("file", "source.csv", "text/csv", CSV.getBytes(StandardCharsets.UTF_8)))
                .get("analysisId");
    }

    @Test
    @DisplayName("Test names resolve to real reference and response IDs without changing import bodies")
    void testNamesResolveToRealReferenceAndResponseIdsWithoutChangingImportBodies() throws Exception {
        for (boolean targetBound : List.of(false, true)) {
            String id = analyze(targetBound);
            clearInvocations(access, units, storage);
            PreviewRequest request = request();
            byte[] original = mapper.writeValueAsBytes(request.aggregations);
            if (targetBound) {
                request.target = null;
            }
            AnalysisModels.Preview result = sessions.preview("alice", id, request);
            Assertions.assertEquals(
                    List.of("target-a", "target-b"),
                    result.aggregations.stream()
                            .map(a -> a.target.spatialUnitId())
                            .toList());
            Assertions.assertFalse(result.findings.stream().anyMatch(f -> "ERROR".equals(f.severity())));
            Assertions.assertNotNull(result.source);
            verify(units).getAllSpatialUnitFeaturesById("source-id", null);
            verify(units).getAllSpatialUnitFeaturesById("target-a", null);
            verify(units).getAllSpatialUnitFeaturesById("target-b", null);
            verify(access).requireWrite(new Target("INDICATOR", "indicator", "target-a"));
            verify(access).requireWrite(new Target("INDICATOR", "indicator", "target-b"));
            Assertions.assertArrayEquals(original, mapper.writeValueAsBytes(request.aggregations));
            sessions.delete("alice", id);
        }
    }

    @Test
    @DisplayName("Test absent ambiguous source and duplicate resolved targets cannot release source")
    void testAbsentAmbiguousSourceAndDuplicateResolvedTargetsCannotReleaseSource() throws Exception {
        String id = analyze(false);
        for (List<SpatialUnitOverviewType> catalogue : List.of(
                List.of(unit("target-b", "Cities")),
                List.of(unit("target-a", "Districts"), unit("other-id", "Districts"), unit("target-b", "Cities")),
                List.of(unit("source-id", "Districts"), unit("target-b", "Cities")),
                List.of(unit("target-a", "Districts"), unit("target-a", "Cities")))) {
            when(units.getSpatialUnits()).thenReturn(catalogue);
            Assertions.assertThrows(AnalysisRejectedException.class, () -> sessions.preview("alice", id, request()));
        }
        verify(units, never()).getAllSpatialUnitFeaturesById(anyString(), any());
        verify(storage, never()).release(any(), any(), any());
        sessions.delete("alice", id);
    }

    @Test
    @DisplayName("Test inaccessible catalogue and denied resolved target block all references")
    void testInaccessibleCatalogueAndDeniedResolvedTargetBlockAllReferences() throws Exception {
        String id = analyze(false);
        doThrow(new ResourceAccessException("offline stub"))
                .when(units)
                .getSpatialUnits();
        Assertions.assertEquals(
                403,
                Assertions.assertThrows(AnalysisRejectedException.class, () -> sessions.preview("alice", id, request()))
                        .getStatus());
        doReturn(List.of(unit("target-a", "Districts"), unit("target-b", "Cities")))
                .when(units)
                .getSpatialUnits();
        doThrow(new AnalysisRejectedException(403, "TARGET_FORBIDDEN", "denied"))
                .when(access)
                .requireWrite(new Target("INDICATOR", "indicator", "target-b"));
        Assertions.assertEquals(
                403,
                Assertions.assertThrows(AnalysisRejectedException.class, () -> sessions.preview("alice", id, request()))
                        .getStatus());
        verify(units, never()).getAllSpatialUnitFeaturesById(anyString(), any());
        verify(storage, never()).release(any(), any(), any());
        sessions.delete("alice", id);
    }

    @Test
    @DisplayName("Test source name and duplicate keys are rejected and missing resolved reference does not stage")
    void testSourceNameAndDuplicateKeysAreRejectedAndMissingResolvedReferenceDoesNotStage() throws Exception {
        String id = analyze(false);
        PreviewRequest source = request();
        source.aggregations.get(0).getIndicatorPutBody().applicableSpatialUnit("Source areas");
        Assertions.assertThrows(AnalysisRejectedException.class, () -> sessions.preview("alice", id, source));
        PreviewRequest duplicate = request();
        duplicate.aggregations.get(1).spatialReferenceKeyProperty("district");
        Assertions.assertThrows(AnalysisRejectedException.class, () -> sessions.preview("alice", id, duplicate));
        doThrow(HttpClientErrorException.create(
                        HttpStatus.NOT_FOUND, "missing", null, null, null))
                .when(units)
                .getAllSpatialUnitFeaturesById("target-b", null);
        Assertions.assertEquals(
                422,
                Assertions.assertThrows(AnalysisRejectedException.class, () -> sessions.preview("alice", id, request()))
                        .getStatus());
        verify(storage, never()).release(any(), any(), any());
        sessions.delete("alice", id);
    }
}
