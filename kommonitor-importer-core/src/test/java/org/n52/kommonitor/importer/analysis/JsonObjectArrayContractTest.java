package org.n52.kommonitor.importer.analysis;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.n52.kommonitor.importer.converter.AbstractConverter;
import org.n52.kommonitor.importer.converter.ConverterParameter;
import org.n52.kommonitor.importer.converter.ConverterRepository;
import org.n52.kommonitor.importer.converter.JsonObjectArrayIndicatorConverter;
import org.n52.kommonitor.importer.converter.JsonObjectArrayParser;
import org.n52.kommonitor.importer.converter.TableConverter_latLon;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.entities.IndicatorValue;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.AggregationType;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.IndicatorPropertyMappingType;
import org.n52.kommonitor.models.TimeseriesMappingType;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;

public class JsonObjectArrayContractTest {

    private static final byte[] SOURCE = ("[{\"ID\":\"001\",\"parent\":\"010\",\"DATE_2024-12-31\":12.5,"
                    + "\"DATE_2025-12-31\":null,\"DATE_2025-02-30\":3}]")
            .getBytes(StandardCharsets.UTF_8);
    private final StructureAnalyzer analyzer = new StructureAnalyzer();

    @Test
    @DisplayName("Test analyzes array preserving keys and rejecting invalid dates")
    void testAnalyzesArrayPreservingKeysAndRejectingInvalidDates() throws Exception {
        try (AnalysisModels.Document doc = analyzer.analyze(SOURCE, "application/json", "UTF-8", null, null, null)) {
            Assertions.assertEquals("objects", doc.selectedStructure);
            Assertions.assertEquals("001", doc.sourceRows.get(0).values().get("ID"));
            Assertions.assertEquals(1, doc.sourceRows.get(0).sourcePosition().row());
            JsonNode tree = JsonMapper.builder()
                    .findAndAddModules()
                    .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
                    .build()
                    .valueToTree(doc);
            Assertions.assertEquals(2, tree.path("timeseriesSuggestions").size());
            Assertions.assertEquals(
                    "2024-12-31",
                    tree.path("timeseriesSuggestions").get(0).path("timestamp").asText());
            Assertions.assertTrue(doc.findings.stream()
                    .anyMatch(f ->
                            f.code().equals("INVALID_DATE_FIELD") && f.message().contains("DATE_2025-02-30")));
        }
    }

    @Test
    @DisplayName("Test rejects nested arrays and GeoJSON confusion")
    void testRejectsNestedArraysAndGeojsonConfusion() throws Exception {
        for (String source :
                List.of("[{\"ID\":{\"nested\":1}}]", "[1]", "[{\"ID\":[]} ]", "[{\"ID\":1,\"ID\":2}]", "[] {}")) {
            Assertions.assertThrows(
                    Exception.class,
                    () -> analyzer.analyze(
                            source.getBytes(StandardCharsets.UTF_8), "application/json", "UTF-8", null, null, null));
        }
        Assertions.assertThrows(
                Exception.class, () -> analyzer.analyze(SOURCE, "application/geo+json", "UTF-8", null, null, null));
        try (AnalysisModels.Document doc = analyzer.analyze(
                "{\"type\":\"FeatureCollection\",\"features\":[]}".getBytes(StandardCharsets.UTF_8),
                "application/json",
                "UTF-8",
                null,
                null,
                null)) {
            Assertions.assertEquals("features", doc.selectedStructure);
        }
    }

    @Test
    @DisplayName("Test converter uses decoder and preview for same snapshot")
    void testConverterUsesDecoderAndPreviewForSameSnapshot() throws Exception {
        GeometryHelper geometry = new GeometryHelper();
        geometry.afterPropertiesSet();
        ImportMonitor monitor = new ImportMonitor();
        FeatureDecoder decoder = new FeatureDecoder(geometry, monitor);
        AbstractConverter converter = new JsonObjectArrayIndicatorConverter(decoder);
        converter.afterPropertiesSet();
        Assertions.assertEquals("JSON-Object-Array-Indicator", converter.getName());
        Assertions.assertEquals(Set.of("FILE", "HTTP"), converter.getSupportedDatasources());
        ConverterDefinitionType definition = new ConverterDefinitionType()
                .name(converter.getName())
                .mimeType("application/json")
                .encoding("UTF-8")
                .encodingMethod(ConverterDefinitionType.EncodingMethodEnum.MANUAL)
                .parameters(List.of());
        IndicatorPropertyMappingType mapping = new IndicatorPropertyMappingType()
                .spatialReferenceKeyProperty("ID")
                .keepMissingOrNullValueIndicator(true)
                .timeseriesMappings(List.of(
                        new TimeseriesMappingType()
                                .indicatorValueProperty("DATE_2024-12-31")
                                .timestamp(LocalDate.parse("2024-12-31")),
                        new TimeseriesMappingType()
                                .indicatorValueProperty("DATE_2025-12-31")
                                .timestamp(LocalDate.parse("2025-12-31"))));
        byte[] unchanged = SOURCE.clone();
        List<IndicatorValue> values =
                converter.convertIndicators(definition, new Dataset<>(new ByteArrayInputStream(SOURCE)), mapping);
        Assertions.assertEquals("001", values.get(0).getSpatialReferenceKey());
        Assertions.assertEquals(
                12.5f, values.get(0).getTimeSeriesValueList().get(0).getValue());
        Assertions.assertNull(values.get(0).getTimeSeriesValueList().get(1).getValue());
        ConverterRepository repo = mock(ConverterRepository.class);
        when(repo.getConverter(converter.getName())).thenReturn(Optional.of(converter));
        AnalysisModels.PreviewRequest request = new AnalysisModels.PreviewRequest();
        request.converter = definition;
        request.indicatorPropertyMapping = mapping;
        AnalysisModels.Preview preview = new PreviewService(
                        repo,
                        new SourceInspector(repo),
                        monitor,
                        JsonMapper.builder()
                                .findAndAddModules()
                                .build())
                .preview("raw", SOURCE, request);
        Assertions.assertEquals("001", ((IndicatorValue) preview.rows.get(0).converted()).getSpatialReferenceKey());
        Assertions.assertEquals(1, preview.rows.get(0).sourcePositions().get(0).row());
        Assertions.assertArrayEquals(unchanged, SOURCE);
        Path snapshot = Files.createTempFile("raw-json-", ".json");
        try {
            Files.write(snapshot, SOURCE);
            List<IndicatorValue> fromFile =
                    converter.convertIndicators(definition, new Dataset<>(snapshot.toFile()), mapping);
            Assertions.assertEquals(
                    values.get(0).getTimeSeriesValueList().get(0).getValue(),
                    fromFile.get(0).getTimeSeriesValueList().get(0).getValue());
            Assertions.assertArrayEquals(unchanged, Files.readAllBytes(snapshot));
        } finally {
            Files.deleteIfExists(snapshot);
        }
        mapping.setKeepMissingOrNullValueIndicator(false);
        Assertions.assertEquals(
                1,
                converter
                        .convertIndicators(definition, new Dataset<>(new ByteArrayInputStream(SOURCE)), mapping)
                        .get(0)
                        .getTimeSeriesValueList()
                        .size());
        AggregationType aggregation = new AggregationType().spatialReferenceKeyProperty("parent");
        Assertions.assertFalse(converter
                .convertIndicators(
                        definition, new Dataset<>(new ByteArrayInputStream(SOURCE)), mapping, List.of(aggregation))
                .get(0)
                .getUpperSpatialUnitReferences()
                .isEmpty());
    }

    @Test
    @DisplayName("Test xy catalog uses column names")
    void testXyCatalogUsesColumnNames() {
        TableConverter_latLon converter = new TableConverter_latLon(null);
        converter.afterPropertiesSet();
        Assertions.assertTrue(converter.getConverterParameters().stream()
                .filter(p ->
                        p.getName().startsWith("X_Koordinat") || p.getName().startsWith("Y_Koordinat"))
                .allMatch(p -> p.getType() == ConverterParameter.ParameterTypeValues.STRING));
    }

    @Test
    @DisplayName("Test preview reports dates beyond its row limit")
    void testPreviewReportsDatesBeyondItsRowLimit() throws Exception {
        byte[] source =
                """
                [{"ID":"001","DATE_2024-12-31":12.5},
                 {"ID":"002","DATE_2025-12-31":13.5}]
                """
                        .getBytes(StandardCharsets.UTF_8);
        GeometryHelper geometry = new GeometryHelper();
        geometry.afterPropertiesSet();
        ImportMonitor monitor = new ImportMonitor();
        JsonObjectArrayIndicatorConverter converter =
                new JsonObjectArrayIndicatorConverter(new FeatureDecoder(geometry, monitor));
        converter.afterPropertiesSet();
        ConverterRepository repo = mock(ConverterRepository.class);
        when(repo.getConverter(converter.getName())).thenReturn(Optional.of(converter));
        AnalysisModels.PreviewRequest request = new AnalysisModels.PreviewRequest();
        request.converter = new ConverterDefinitionType()
                .name(converter.getName())
                .mimeType("application/json")
                .encoding("UTF-8");
        try (AnalysisModels.Document document = analyzer.analyze(source, "application/json", null, null, null, null)) {
            request.indicatorPropertyMapping = new IndicatorPropertyMappingType()
                    .spatialReferenceKeyProperty("ID")
                    .keepMissingOrNullValueIndicator(false)
                    .timeseriesMappings(document.timeseriesSuggestions);
        }
        request.limit = 1;
        AnalysisModels.Preview preview = new PreviewService(
                        repo, new SourceInspector(repo), monitor, new ObjectMapper())
                .preview("limited", source, request);

        Assertions.assertTrue(preview.truncated);
        Assertions.assertEquals(1, preview.rows.size());
        AnalysisModels.Finding dates = preview.findings.stream()
                .filter(finding -> finding.code().equals("IMPORT_DATES"))
                .findFirst()
                .orElseThrow();
        Assertions.assertEquals(2, dates.count());
        Assertions.assertTrue(dates.message().contains("2024-12-31"));
        Assertions.assertTrue(dates.message().contains("2025-12-31"));
    }

    @Test
    @DisplayName("Test parser bounds and analysis deadline remain effective")
    void testParserBoundsAndAnalysisDeadlineRemainEffective() {
        IOException byteLimit = Assertions.assertThrows(
                IOException.class,
                () -> JsonObjectArrayParser.parse(new InputStream() {
                    boolean start = true;

                    @Override
                    public int read() {
                        if (start) {
                            start = false;
                            return '[';
                        }
                        return ' ';
                    }

                    @Override
                    public int read(byte[] bytes, int offset, int length) {
                        Arrays.fill(bytes, offset, offset + length, (byte) ' ');
                        if (start) {
                            bytes[offset] = '[';
                            start = false;
                        }
                        return length;
                    }
                }));
        Assertions.assertTrue(byteLimit.getMessage().contains("20 MiB"));
        String tooMany = "[" + "{\"ID\":1},".repeat(100000) + "{\"ID\":1}]";
        IOException rows = Assertions.assertThrows(
                IOException.class,
                () -> JsonObjectArrayParser.parse(new ByteArrayInputStream(tooMany.getBytes(StandardCharsets.UTF_8))));
        Assertions.assertTrue(rows.getMessage().contains("100000"));
        StringBuilder wide = new StringBuilder("[{");
        for (int i = 0; i < 1001; i++) {
            if (i > 0) {
                wide.append(',');
            }
            wide.append('"').append(i).append("\":0");
        }
        wide.append("}]");
        Assertions.assertThrows(
                IOException.class,
                () -> JsonObjectArrayParser.parse(
                        new ByteArrayInputStream(wide.toString().getBytes(StandardCharsets.UTF_8))));
        try (AnalysisBudget budget = new AnalysisBudget(-1)) {
            Assertions.assertThrows(
                    AnalysisRejectedException.class,
                    () -> JsonObjectArrayParser.parse(new ByteArrayInputStream(SOURCE)));
        }
    }

    @Test
    @DisplayName("Test structure failures name row and field and UTF-8 BOM is supported")
    void testStructureFailuresNameRowAndFieldAndUtf8BomIsSupported() throws Exception {
        IOException invalid = Assertions.assertThrows(
                IOException.class,
                () -> JsonObjectArrayParser.parse(
                        new ByteArrayInputStream("[{\"ID\":{}}]".getBytes(StandardCharsets.UTF_8))));
        Assertions.assertTrue(invalid.getMessage().contains("row 1 field 'ID'"));
        AnalysisRejectedException publicFailure = Assertions.assertThrows(
                AnalysisRejectedException.class,
                () -> analyzer.analyze(
                        "[{\"ID\":{}}]".getBytes(StandardCharsets.UTF_8),
                        "application/json",
                        "UTF-8",
                        null,
                        null,
                        null));
        Assertions.assertEquals("JSON_ARRAY_INVALID", publicFailure.getCode());
        Assertions.assertTrue(publicFailure.getMessage().contains("row 1 field 'ID'"));
        JsonObjectArrayParser.Table valid = JsonObjectArrayParser.parse(new ByteArrayInputStream(
                "\uFEFF[{\"ID\":\"001\",\"name\":\"M\u00fcnster\"}]".getBytes(StandardCharsets.UTF_8)));
        Assertions.assertEquals("M\u00fcnster", valid.rows().get(0).values().get("name"));
        Assertions.assertThrows(
                IOException.class,
                () -> JsonObjectArrayParser.parse(new ByteArrayInputStream(
                        new byte[] {'[', '{', '"', 'x', '"', ':', '"', (byte) 0xff, '"', '}', ']'})));
    }
}
