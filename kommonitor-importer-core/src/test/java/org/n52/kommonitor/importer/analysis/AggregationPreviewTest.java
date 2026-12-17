package org.n52.kommonitor.importer.analysis;

import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyList;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Preview;
import org.n52.kommonitor.importer.analysis.AnalysisModels.PreviewRequest;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Reference;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Target;
import org.n52.kommonitor.importer.calculator.IndicatorCalculator;
import org.n52.kommonitor.importer.converter.ConverterRepository;
import org.n52.kommonitor.importer.converter.JsonObjectArrayIndicatorConverter;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.entities.IndicatorValue;
import org.n52.kommonitor.importer.entities.TimeseriesValue;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.AggregationType;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.IndicatorPropertyMappingType;
import org.n52.kommonitor.models.TimeseriesMappingType;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

public class AggregationPreviewTest {

    private final ObjectMapper mapper =
            JsonMapper.builder().findAndAddModules().build();
    private PreviewService service;
    private JsonObjectArrayIndicatorConverter converter;
    private static final byte[] SOURCE = ("[{\"ID\":\"001\",\"parent\":\"010\",\"a\":2,\"b\":null},"
                    + "{\"ID\":\"002\",\"parent\":\"010\",\"a\":4,\"b\":8},"
                    + "{\"ID\":\"003\",\"parent\":\"020\",\"a\":9,\"b\":3}]")
            .getBytes(StandardCharsets.UTF_8);

    @BeforeEach
    void setup() throws Exception {
        GeometryHelper geometry = new GeometryHelper();
        geometry.afterPropertiesSet();
        ImportMonitor monitor = new ImportMonitor();
        converter = spy(new JsonObjectArrayIndicatorConverter(new FeatureDecoder(geometry, monitor)));
        converter.afterPropertiesSet();
        ConverterRepository repo = mock(ConverterRepository.class);
        when(repo.getConverter(converter.getName())).thenReturn(Optional.of(converter));
        service = new PreviewService(repo, new SourceInspector(repo), monitor, mapper);
    }

    private Preview preview(byte[] source, PreviewRequest request) throws Exception {
        Path path = Files.createTempFile("aggregation-resolved-", ".json");
        try {
            Files.write(path, source);
            return preview(path, request, new Reference(), null, false, Map.of());
        } finally {
            Files.deleteIfExists(path);
        }
    }

    private Preview preview(
            Path path,
            PreviewRequest request,
            Reference reference,
            double[] extent,
            boolean crs,
            Map<String, Reference> references)
            throws Exception {
        return service.preview(
                "id",
                path,
                request,
                reference,
                extent,
                crs,
                references,
                PreviewService.aggregationTargets(request, name -> name));
    }

    private PreviewRequest request(String function) throws Exception {
        PreviewRequest request = new PreviewRequest();
        request.target = new Target("INDICATOR", "indicator", "base");
        request.limit = 1;
        request.converter = new ConverterDefinitionType()
                .name("JSON-Object-Array-Indicator")
                .mimeType("application/json")
                .encoding("UTF-8")
                .encodingMethod(ConverterDefinitionType.EncodingMethodEnum.MANUAL)
                .parameters(List.of());
        request.indicatorPropertyMapping = new IndicatorPropertyMappingType()
                .spatialReferenceKeyProperty("ID")
                .keepMissingOrNullValueIndicator(true)
                .timeseriesMappings(List.of(
                        new TimeseriesMappingType().indicatorValueProperty("a").timestamp(LocalDate.of(2024, 12, 31)),
                        new TimeseriesMappingType().indicatorValueProperty("b").timestamp(LocalDate.of(2025, 12, 31))));
        JsonNode tree = mapper.valueToTree(request);
        ((ObjectNode) tree)
                .set(
                        "aggregations",
                        mapper.readTree(
                                "[{\"aggregateFunction\":\"" + function
                                        + "\",\"spatialReferenceKeyProperty\":\"parent\",\"indicatorPutBody\":{\"applicableSpatialUnit\":\"upper\",\"permissions\":[],\"ownerId\":\"owner\",\"isPublic\":false,\"indicatorValues\":[]}}]"));
        return mapper.treeToValue(tree, PreviewRequest.class);
    }

    @Test
    @DisplayName("Test calculates actual bounded grouped values with positions")
    void testCalculatesActualBoundedGroupedValuesWithPositions() throws Exception {
        JsonNode result = mapper.valueToTree(preview(SOURCE, request("SUM")));
        JsonNode aggregation = result.path("aggregations").get(0);
        Assertions.assertNotNull(aggregation, "Actual aggregation output is required");
        Assertions.assertEquals(
                "upper", aggregation.path("target").path("spatialUnitId").asText());
        Assertions.assertEquals(3, aggregation.path("checkedRows").asInt());
        Assertions.assertEquals(2, aggregation.path("totalRows").asInt());
        Assertions.assertTrue(aggregation.path("truncated").asBoolean());
        Assertions.assertEquals(1, aggregation.path("rows").size());
        JsonNode row = aggregation.path("rows").get(0);
        Assertions.assertEquals(
                "010", row.path("converted").path("spatialReferenceKey").asText());
        Assertions.assertEquals(6f, (float) row.path("converted")
                .path("timeSeriesValueList")
                .get(0)
                .path("value")
                .asDouble());
        Assertions.assertEquals(2, row.path("sourcePositions").size());
    }

    @Test
    @DisplayName("Test all six functions keep two timestamps and null semantics")
    void testAllSixFunctionsKeepTwoTimestampsAndNullSemantics() throws Exception {
        Map<String, Float> expected = Map.of("COUNT", 2f, "MEAN", 3f, "MAX", 4f, "MIN", 2f, "SUM", 6f, "MEDIAN", 3f);
        for (Map.Entry<String, Float> entry : expected.entrySet()) {
            PreviewRequest request = request(entry.getKey());
            request.limit = 100;
            Preview preview = preview(SOURCE, request);
            Assertions.assertFalse(
                    preview.findings.stream().anyMatch(f -> f.severity().equals("ERROR")));
            AnalysisModels.AggregationPreview target = preview.aggregations.get(0);
            Assertions.assertEquals(2, target.rows.size());
            Assertions.assertFalse(target.truncated);
            IndicatorValue value = (IndicatorValue) target.rows.get(0).converted();
            Assertions.assertEquals("010", value.getSpatialReferenceKey());
            Assertions.assertEquals(
                    entry.getValue(), value.getTimeSeriesValueList().get(0).getValue());
            Assertions.assertEquals(
                    "COUNT".equals(entry.getKey()) ? 1f : 8f,
                    value.getTimeSeriesValueList().get(1).getValue());
            Assertions.assertEquals(
                    LocalDate.of(2025, 12, 31),
                    value.getTimeSeriesValueList().get(1).getTimestamp());
            List<IndicatorValue> decoded = converter.convertIndicators(
                    request.converter,
                    new Dataset<>(new ByteArrayInputStream(SOURCE)),
                    request.indicatorPropertyMapping,
                    request.aggregations);
            List<IndicatorValue> oracle = new IndicatorCalculator()
                    .aggregate(decoded, request.aggregations.get(0).getAggregateFunction(), "parent");
            Assertions.assertEquals(
                    oracle.stream()
                            .filter(v -> v.getSpatialReferenceKey().equals("010"))
                            .findFirst()
                            .orElseThrow()
                            .getTimeSeriesValueList()
                            .stream()
                            .filter(v -> v.getTimestamp().equals(LocalDate.of(2024, 12, 31)))
                            .findFirst()
                            .orElseThrow()
                            .getValue(),
                    entry.getValue());
            Assertions.assertTrue(target.findings.stream()
                    .anyMatch(f ->
                            f.code().equals("NOT_CHECKABLE") && f.category().equals("KEY")));
        }
    }

    @Test
    @DisplayName("Test rejects duplicates base target incomplete definitions and non indicators")
    void testRejectsDuplicatesBaseTargetIncompleteDefinitionsAndNonIndicators() throws Exception {
        PreviewRequest request = request("SUM");
        AggregationType first = request.aggregations.get(0);
        request.aggregations = List.of(first, first);
        Assertions.assertThrows(AnalysisRejectedException.class, () -> preview(SOURCE, request));
        AggregationType second = mapper.readValue(mapper.writeValueAsBytes(first), AggregationType.class);
        second.getIndicatorPutBody().applicableSpatialUnit("other");
        request.aggregations = List.of(first, second);
        Assertions.assertThrows(AnalysisRejectedException.class, () -> preview(SOURCE, request));
        second.spatialReferenceKeyProperty("other");
        second.getIndicatorPutBody().applicableSpatialUnit("upper");
        Assertions.assertThrows(AnalysisRejectedException.class, () -> preview(SOURCE, request));
        request.aggregations = List.of(first);
        first.getIndicatorPutBody().applicableSpatialUnit("base");
        Assertions.assertThrows(AnalysisRejectedException.class, () -> preview(SOURCE, request));
        first.getIndicatorPutBody().applicableSpatialUnit("upper");
        first.setAggregateFunction(null);
        Assertions.assertThrows(AnalysisRejectedException.class, () -> preview(SOURCE, request));
        first.aggregateFunction(AggregationType.AggregateFunctionEnum.SUM);
        first.getIndicatorPutBody().setOwnerId(null);
        Assertions.assertThrows(AnalysisRejectedException.class, () -> preview(SOURCE, request));
        first.getIndicatorPutBody().ownerId("owner");
        request.target = new Target("INDICATOR", null, "base");
        Assertions.assertThrows(AnalysisRejectedException.class, () -> preview(SOURCE, request));
        for (String type : List.of("GEORESOURCE", "SPATIAL_UNIT")) {
            request.target = new Target(type, "id", null);
            Assertions.assertThrows(AnalysisRejectedException.class, () -> preview(SOURCE, request));
        }
        Assertions.assertThrows(Exception.class, () -> request("NOT_A_FUNCTION"));
    }

    @Test
    @DisplayName("Test missing null blank and conflicting group keys are blocking")
    void testMissingNullBlankAndConflictingGroupKeysAreBlocking() throws Exception {
        for (String source : List.of(
                "[{\"ID\":\"001\",\"a\":1}]",
                "[{\"ID\":\"001\",\"parent\":null,\"a\":1}]",
                "[{\"ID\":\"001\",\"parent\":\" \",\"a\":1}]",
                "[{\"ID\":\"001\",\"parent\":\"010\",\"a\":1},{\"ID\":\"001\",\"parent\":\"020\",\"a\":2}]")) {
            Preview result = preview(source.getBytes(StandardCharsets.UTF_8), request("SUM"));
            Assertions.assertTrue(result.findings.stream()
                    .anyMatch(f -> f.severity().equals("ERROR") && f.category().equals("AGGREGATION")));
            Assertions.assertNull(result.source);
        }
    }

    @Test
    @DisplayName("Test converter that loses grouping keys cannot approve aggregations")
    void testConverterThatLosesGroupingKeysCannotApproveAggregations() throws Exception {
        PreviewRequest request = request("SUM");
        doReturn(List.of(new IndicatorValue("001", List.of(new TimeseriesValue<>(2f, LocalDate.of(2024, 12, 31))))))
                .when(converter)
                .convertIndicators(any(), any(), any(), anyList());
        Preview result = preview(SOURCE, request);
        Assertions.assertTrue(result.findings.stream()
                .anyMatch(f -> f.code().equals("AGGREGATION_REFERENCE_LOST")
                        && f.severity().equals("ERROR")));
        Assertions.assertEquals(0, result.aggregations.get(0).rows.size());
    }

    @Test
    @DisplayName("Test function target and metadata changes invalidate fingerprint")
    void testFunctionTargetAndMetadataChangesInvalidateFingerprint() throws Exception {
        PreviewRequest request = request("SUM");
        String initial = preview(SOURCE, request).configurationFingerprint;
        request.aggregations.get(0).aggregateFunction(AggregationType.AggregateFunctionEnum.MEAN);
        Assertions.assertNotEquals(initial, preview(SOURCE, request).configurationFingerprint);
        request.aggregations.get(0).aggregateFunction(AggregationType.AggregateFunctionEnum.SUM);
        request.aggregations.get(0).getIndicatorPutBody().ownerId("changed");
        Assertions.assertNotEquals(initial, preview(SOURCE, request).configurationFingerprint);
        request.aggregations.get(0).getIndicatorPutBody().ownerId("owner").applicableSpatialUnit("other");
        Assertions.assertNotEquals(initial, preview(SOURCE, request).configurationFingerprint);
    }

    @Test
    @DisplayName("Test domain checks use calculated target values and own reference")
    void testDomainChecksUseCalculatedTargetValuesAndOwnReference() throws Exception {
        PreviewRequest request = request("SUM");
        Reference base = new Reference();
        base.keys = Set.of("001", "002", "003");
        Reference target = new Reference();
        target.keys = Set.of("010", "020");
        target.minimum = 0d;
        target.maximum = 5d;
        target.dates.put("010", Set.of(LocalDate.of(2024, 12, 31), LocalDate.of(2025, 12, 31)));
        Path path = Files.createTempFile("aggregation-test-", ".json");
        try {
            Files.write(path, SOURCE);
            Preview result = preview(path, request, base, null, false, Map.of("upper", target));
            Assertions.assertFalse(
                    result.findings.stream().anyMatch(f -> f.severity().equals("ERROR")));
            Assertions.assertTrue(result.aggregations.get(0).findings.stream()
                    .anyMatch(f -> f.category().equals("KEY") && f.code().equals("CHECKED_OK")));
            Assertions.assertTrue(result.aggregations.get(0).findings.stream()
                    .anyMatch(f -> f.code().equals("OUTLIER") && f.count() == 3));
            target.keys = Set.of("not-a-match");
            Assertions.assertTrue(preview(path, request, base, null, false, Map.of("upper", target)).findings.stream()
                    .anyMatch(f -> f.code().equals("NO_ASSIGNABLE_KEY")));
        } finally {
            Files.deleteIfExists(path);
        }
    }

    @Test
    @DisplayName("Test resolved identity participates in fingerprint and unresolved preview is rejected")
    void testResolvedIdentityParticipatesInFingerprintAndUnresolvedPreviewIsRejected() throws Exception {
        PreviewRequest request = request("SUM");
        Path path = Files.createTempFile("aggregation-identity-", ".json");
        try {
            Files.write(path, SOURCE);
            Preview a = service.preview(
                    "id",
                    path,
                    request,
                    new Reference(),
                    null,
                    false,
                    Map.of(),
                    List.of(new Target("INDICATOR", "indicator", "target-a")));
            Preview b = service.preview(
                    "id",
                    path,
                    request,
                    new Reference(),
                    null,
                    false,
                    Map.of(),
                    List.of(new Target("INDICATOR", "indicator", "target-b")));
            Assertions.assertNotEquals(a.configurationFingerprint, b.configurationFingerprint);
            Assertions.assertEquals(
                    "upper", request.aggregations.get(0).getIndicatorPutBody().getApplicableSpatialUnit());
            Assertions.assertThrows(AnalysisRejectedException.class, () -> service.preview("id", SOURCE, request));
        } finally {
            Files.deleteIfExists(path);
        }
    }

    @Test
    @DisplayName("Test source position examples are bounded and single preview stays compatible")
    void testSourcePositionExamplesAreBoundedAndSinglePreviewStaysCompatible() throws Exception {
        String source = "["
                + IntStream.range(0, 9)
                        .mapToObj(i -> "{\"ID\":\"" + i + "\",\"parent\":\"010\",\"a\":1,\"b\":2}")
                        .collect(Collectors.joining(","))
                + "]";
        Preview result = preview(source.getBytes(StandardCharsets.UTF_8), request("COUNT"));
        Assertions.assertEquals(
                5, result.aggregations.get(0).rows.get(0).sourcePositions().size());
        Assertions.assertEquals(9, result.aggregations.get(0).checkedRows);
        PreviewRequest single = request("SUM");
        single.aggregations = null;
        Preview plain = preview(SOURCE, single);
        Assertions.assertTrue(plain.aggregations.isEmpty());
        Assertions.assertEquals("001", ((IndicatorValue) plain.rows.get(0).converted()).getSpatialReferenceKey());
        Assertions.assertEquals("FeatureCollection", plain.featureCollection.get("type"));
    }
}
