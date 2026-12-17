package org.n52.kommonitor.importer.analysis;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Checks;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Position;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Preview;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.PreviewRequest;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Reference;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.n52.kommonitor.importer.converter.APIFeaturesConverter;
import org.n52.kommonitor.importer.converter.AbstractConverter;
import org.n52.kommonitor.importer.converter.ConverterRepository;
import org.n52.kommonitor.importer.converter.GeoJsonConverter;
import org.n52.kommonitor.importer.converter.ShapeConverter;
import org.n52.kommonitor.importer.converter.TableConverter_indicator;
import org.n52.kommonitor.importer.converter.WFSv1Converter;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.IndicatorValue;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.IndicatorPropertyMappingType;
import org.n52.kommonitor.models.ParameterValueType;
import org.n52.kommonitor.models.SpatialResourcePropertyMappingType;
import org.n52.kommonitor.models.TimeseriesMappingType;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

public class AnalysisPreviewTest {

    private PreviewService service;
    private SourceInspector inspector;
    private ConverterRepository repository;
    private FeatureDecoder decoder;

    @BeforeEach
    void setup() throws Exception {
        GeometryHelper geometry = new GeometryHelper();
        geometry.afterPropertiesSet();
        ImportMonitor monitor = new ImportMonitor();
        decoder = new FeatureDecoder(geometry, monitor);
        repository = mock(ConverterRepository.class);
        for (AbstractConverter converter : List.of(
                new TableConverter_indicator(decoder),
                new GeoJsonConverter(decoder),
                new APIFeaturesConverter(decoder),
                new WFSv1Converter(decoder),
                new ShapeConverter(decoder))) {
            converter.afterPropertiesSet();
            when(repository.getConverter(converter.getName())).thenReturn(Optional.of(converter));
        }
        inspector = new SourceInspector(repository);
        service = new PreviewService(
                repository,
                inspector,
                monitor,
                JsonMapper.builder()
                        .findAndAddModules()
                        .build());
    }

    private PreviewRequest request() {
        PreviewRequest request = new PreviewRequest();
        request.converter = new ConverterDefinitionType()
                .name("Tabelle_Zeitreihe_zu_Indikator")
                .mimeType("text/csv")
                .encoding("UTF-8")
                .encodingMethod(ConverterDefinitionType.EncodingMethodEnum.MANUAL)
                .parameters(new ArrayList<>(
                        List.of(new ParameterValueType().name("Trennzeichen").value(";"))));
        request.indicatorPropertyMapping = new IndicatorPropertyMappingType()
                .spatialReferenceKeyProperty("ags")
                .keepMissingOrNullValueIndicator(false)
                .timeseriesMappings(List.of(new TimeseriesMappingType()
                        .indicatorValueProperty("wert")
                        .timestampProperty("datum")));
        return request;
    }

    @Test
    @DisplayName("Test CSV indicator preview request converts grouped values")
    void testCsvIndicatorPreviewRequestConvertsGroupedValues() throws Exception {
        PreviewRequest request = request();
        request.converter.setEncoding("ISO-8859-1");
        request.converter
                .getParameters()
                .add(new ParameterValueType().name("DateFormat").value("yyyy-MM-dd"));
        request.converter
                .getParameters()
                .add(new ParameterValueType().name("Worksheet").value("table"));
        request.indicatorPropertyMapping.setKeepMissingOrNullValueIndicator(true);
        request.limit = 50;
        request.checks = new Checks();
        Reference reference = new Reference();
        reference.keys = Set.of("001", "002");
        reference.minimum = 10d;
        reference.maximum = 20d;
        reference.dates.put("001", Set.of(LocalDate.parse("2025-01-01")));
        byte[] source =
                "ags;datum;wert\n001;2026-01-01;12,1\n002;2026-01-01;13,2\n001;2026-02-01;14,3\n002;2026-02-01;15,4\n"
                        .getBytes(StandardCharsets.ISO_8859_1);
        Preview result = service.preview("csv-indicator", source, request, reference);
        Assertions.assertEquals(4, result.checkedRows);
        Assertions.assertEquals(2, result.rows.size());
        Assertions.assertEquals(
                12.1f,
                ((IndicatorValue) result.rows.get(0).converted())
                        .getTimeSeriesValueList()
                        .get(0)
                        .getValue());
        Assertions.assertFalse(
                result.findings.stream().anyMatch(f -> f.severity().equals("ERROR")));
    }

    @Test
    @DisplayName("Test ASCII CSV defaults to UTF-8")
    void testAsciiCsvDefaultsToUtf8() throws Exception {
        byte[] source = "ags;datum;wert\n001;2026-01-01;12\n".getBytes(StandardCharsets.US_ASCII);
        try (AnalysisModels.Document document =
                new StructureAnalyzer().analyze(source, "text/csv", null, ";", null, null)) {
            Assertions.assertEquals("UTF-8", document.encoding);
        }
    }

    @Test
    @DisplayName("Test CSV analysis and conversion preserve accented keys")
    void testCsvAnalysisAndConversionPreserveAccentedKeys() throws Exception {
        for (Charset encoding : List.of(StandardCharsets.UTF_8, StandardCharsets.ISO_8859_1)) {
            byte[] source = ("ags;datum;wert\nRüttenscheid;2026-01-01;12\n" + "Altendorf-Süd;2026-01-01;13\n")
                    .getBytes(encoding);
            try (AnalysisModels.Document document =
                    new StructureAnalyzer().analyze(source, "text/csv", null, ";", null, null)) {
                Assertions.assertEquals(encoding.name(), document.encoding);
            }
            PreviewRequest request = request();
            request.converter.setEncoding(encoding.name());
            request.converter.setEncodingMethod(ConverterDefinitionType.EncodingMethodEnum.AUTO);
            Preview result = service.preview("encoding", source, request);
            Assertions.assertEquals(
                    Set.of("Rüttenscheid", "Altendorf-Süd"),
                    result.rows.stream()
                            .map(row -> ((IndicatorValue) row.converted()).getSpatialReferenceKey())
                            .collect(Collectors.toSet()));
        }
    }

    @Test
    @DisplayName("Test preview uses actual converter and all grouped source positions")
    void testPreviewUsesActualConverterAndAllGroupedSourcePositions() throws Exception {
        byte[] source = "ags;datum;wert;alternative\n001;2025-01-01;12;99\n\n001;2025-03-01;15;98\n"
                .getBytes(StandardCharsets.UTF_8);
        PreviewRequest request = request();
        request.checks = new Checks();
        request.checks.referenceKeys = List.of("001");
        request.checks.timeIntervalMonths = 1;
        Reference reference = new Reference();
        reference.keys = Set.of("001");
        reference.intervalMonths = 1;
        reference.dates.put("001", Set.of(LocalDate.parse("2025-01-01")));
        Preview result = service.preview("session", source, request, reference);
        Assertions.assertEquals(1, result.rows.size());
        IndicatorValue value = (IndicatorValue) result.rows.get(0).converted();
        Assertions.assertEquals("001", value.getSpatialReferenceKey());
        Assertions.assertEquals(12f, value.getTimeSeriesValueList().get(0).getValue());
        Assertions.assertEquals(
                List.of(2L, 4L),
                result.rows.get(0).sourcePositions().stream().map(Position::row).toList());
        Assertions.assertTrue(result.findings.stream()
                .anyMatch(f -> f.code().equals("TIME_GAP") && f.sourcePosition().row() == 4));
        String fingerprint = result.configurationFingerprint;
        request.indicatorPropertyMapping.getTimeseriesMappings().get(0).setIndicatorValueProperty("alternative");
        Preview changed = service.preview("session", source, request);
        Assertions.assertNotEquals(fingerprint, changed.configurationFingerprint);
        Assertions.assertEquals(
                99f,
                ((IndicatorValue) changed.rows.get(0).converted())
                        .getTimeSeriesValueList()
                        .get(0)
                        .getValue());
    }

    @Test
    @DisplayName("Test missing business references are not claimed as passed")
    void testMissingBusinessReferencesAreNotClaimedAsPassed() throws Exception {
        Preview result = service.preview(
                "id", "ags;datum;wert\n001;2025-01-01;12\n".getBytes(StandardCharsets.UTF_8), request());
        for (String category : List.of("KEY", "TIME_GAP", "OUTLIER", "GEOMETRY_COUNT")) {
            Assertions.assertTrue(
                    result.findings.stream()
                            .anyMatch(f ->
                                    f.category().equals(category) && f.code().equals("NOT_CHECKABLE")),
                    category);
        }
    }

    @Test
    @DisplayName("Test indicator map uses all converted areas and only authorized geometry")
    void testIndicatorMapUsesAllConvertedAreasAndOnlyAuthorizedGeometry() throws Exception {
        PreviewRequest request = request();
        request.limit = 1;
        Reference reference = new Reference();
        reference.keys = Set.of("001", "002", "003", "004");
        reference.geometrySrid = 4326;
        ObjectMapper json = new ObjectMapper();
        LinkedHashMap<JsonNode, String> north = new LinkedHashMap<JsonNode, String>();
        north.put(json.readTree("{\"type\":\"Point\",\"coordinates\":[7,51]}"), "Nord");
        north.put(json.readTree("{\"type\":\"Point\",\"coordinates\":[7.1,51]}"), "Alt-Nord");
        reference.geometriesByKey.put("001", north);
        reference.geometriesByKey.put("002", Map.of(json.readTree("{\"type\":\"Point\",\"coordinates\":[8,51]}"), ""));
        reference.geometriesByKey.put(
                "003", Map.of(json.readTree("{\"type\":\"Point\",\"coordinates\":[9,51]}"), "Unaffected"));
        reference.geometriesByKey.put(
                "004", Map.of(json.readTree("{\"type\":\"Point\",\"coordinates\":[9.1,51]}"), "Invalid"));
        // Geometry without an authorized key is never returned.
        reference.geometriesByKey.put(
                "999", Map.of(json.readTree("{\"type\":\"Point\",\"coordinates\":[10,51]}"), "Unauthorized"));
        byte[] source =
                """
                ags;datum;wert
                001;2025-01-01;12
                001;2025-02-01;15
                002;2025-01-01;13
                004;2025-01-01;non-numeric
                999;2025-01-01;14
                """
                        .getBytes(StandardCharsets.UTF_8);

        Preview result = service.preview("map", source, request, reference);
        Assertions.assertEquals(1, result.rows.size());
        Assertions.assertTrue(result.truncated);
        JsonNode features = json.valueToTree(result.featureCollection.get("features"));
        List<String> keys = new ArrayList<>();
        for (JsonNode feature : features) {
            keys.add(feature.path("id").asText());
            Assertions.assertTrue(feature.path("properties").isObject());
        }
        Assertions.assertEquals(2, Collections.frequency(keys, "001"));
        Assertions.assertEquals(1, Collections.frequency(keys, "002"));
        Assertions.assertEquals(3, keys.size());
        Assertions.assertEquals(
                json.readTree("{\"name\":\"Nord\"}"), features.get(0).path("properties"));
        Assertions.assertEquals(
                json.readTree("{\"name\":\"Alt-Nord\"}"), features.get(1).path("properties"));
        Assertions.assertTrue(features.get(2).path("properties").isEmpty());
        Assertions.assertTrue(result.findings.stream().anyMatch(f -> f.code().equals("UNKNOWN_KEY") && f.count() == 1));
    }

    @Test
    @DisplayName("Test indicator map reprojects authorized geometry and leaves unavailable shapes advisory")
    void testIndicatorMapReprojectsAuthorizedGeometryAndLeavesUnavailableShapesAdvisory() throws Exception {
        Reference reference = new Reference();
        reference.keys = Set.of("001", "002");
        reference.geometrySrid = 25832;
        ObjectMapper json = new ObjectMapper();
        reference.geometriesByKey.put(
                "001", Map.of(json.readTree("{\"type\":\"Point\",\"coordinates\":[500000,5700000]}"), ""));
        reference.geometriesByKey.put("002", Map.of(json.readTree("{\"type\":\"Point\",\"coordinates\":[]}"), ""));
        byte[] source = "ags;datum;wert\n001;2025-01-01;12\n002;2025-01-01;13\n".getBytes(StandardCharsets.UTF_8);

        Preview projected = service.preview("map", source, request(), reference);
        Assertions.assertEquals("EPSG:4326", projected.outputCrs);
        JsonNode features = json.valueToTree(projected.featureCollection.get("features"));
        Assertions.assertEquals(1, features.size());
        JsonNode coordinates = features.get(0).path("geometry").path("coordinates");
        Assertions.assertEquals(9.0, coordinates.get(0).asDouble(), 0.001);
        Assertions.assertEquals(51.45, coordinates.get(1).asDouble(), 0.05);
        Assertions.assertTrue(projected.findings.stream()
                .anyMatch(f -> f.code().equals("INDICATOR_MAP_INCOMPLETE")
                        && f.count() == 1
                        && f.severity().equals("NOTE")));

        reference.geometrySrid = null;
        Preview unknownCrs = service.preview("map", source, request(), reference);
        Assertions.assertEquals(2, unknownCrs.rows.size());
        Assertions.assertTrue(((List<?>) unknownCrs.featureCollection.get("features")).isEmpty());
        Assertions.assertFalse(
                unknownCrs.findings.stream().anyMatch(f -> f.severity().equals("ERROR")));
    }

    @Test
    @DisplayName("Test indicator map limits feature count separately from the value table")
    void testIndicatorMapLimitsFeatureCountSeparatelyFromTheValueTable() throws Exception {
        Reference reference = new Reference();
        reference.keys = new HashSet<>();
        reference.geometrySrid = 4326;
        JsonNode geometry = new ObjectMapper().readTree("{\"type\":\"Point\",\"coordinates\":[7,51]}");
        StringBuilder source = new StringBuilder("ags;datum;wert\n");
        for (int index = 120; index >= 1; index--) {
            String key = Integer.toString(1000 + index);
            reference.keys.add(key);
            reference.geometriesByKey.put(key, Map.of(geometry, ""));
            source.append(key).append(";2025-01-01;12\n");
        }
        PreviewRequest request = request();
        request.limit = 2;

        Preview preview =
                service.preview("bounded-map", source.toString().getBytes(StandardCharsets.UTF_8), request, reference);
        Assertions.assertEquals(120, preview.checkedRows);
        Assertions.assertEquals(2, preview.rows.size());
        JsonNode features = new ObjectMapper().valueToTree(preview.featureCollection.get("features"));
        Assertions.assertEquals(100, features.size());
        Assertions.assertEquals("1001", features.get(0).path("id").asText());
        Assertions.assertEquals("1100", features.get(99).path("id").asText());
        Assertions.assertTrue(preview.findings.stream()
                .anyMatch(f -> f.code().equals("INDICATOR_MAP_TRUNCATED")
                        && f.count() == 100
                        && f.severity().equals("NOTE")));
    }

    @Test
    @DisplayName("Test oversized geometry is skipped and does not suppress the following area")
    void testOversizedGeometryIsSkippedAndDoesNotSuppressTheFollowingArea() throws Exception {
        Reference reference = new Reference();
        reference.keys = Set.of("001", "002");
        reference.geometrySrid = 4326;
        ObjectMapper json = new ObjectMapper();
        reference.geometriesByKey.put(
                "001",
                Map.of(
                        json.readTree(
                                "{\"type\":\"MultiPoint\",\"coordinates\":[" + "[7,51],".repeat(42_000) + "[7,51]]}"),
                        ""));
        reference.geometriesByKey.put("002", Map.of(json.readTree("{\"type\":\"Point\",\"coordinates\":[8,51]}"), ""));
        byte[] source = "ags;datum;wert\n001;2025-01-01;12\n002;2025-01-01;13\n".getBytes(StandardCharsets.UTF_8);

        Preview preview = service.preview("bounded-map", source, request(), reference);
        Assertions.assertEquals(2, preview.rows.size());
        JsonNode features = json.valueToTree(preview.featureCollection.get("features"));
        Assertions.assertEquals(1, features.size());
        Assertions.assertEquals("002", features.get(0).path("id").asText());
        Assertions.assertTrue(preview.findings.stream()
                .anyMatch(f -> f.code().equals("INDICATOR_MAP_TRUNCATED")
                        && f.severity().equals("NOTE")));
    }

    @Test
    @DisplayName("Test OGC snapshot produces converter geometry in WGS 84")
    void testOgcSnapshotProducesExistingConverterGeometryInWgs84() throws Exception {
        String json =
                "{\"type\":\"FeatureCollection\",\"features\":[{\"type\":\"Feature\",\"properties\":{\"id\":\"001\",\"name\":\"Nord\"},\"geometry\":{\"type\":\"Point\",\"coordinates\":[7,51]}}]}";
        PreviewRequest request = new PreviewRequest();
        request.converter = new ConverterDefinitionType()
                .name("OGC API - Features")
                .mimeType("application/geo+json")
                .encoding("UTF-8")
                .parameters(new ArrayList<>());
        request.spatialPropertyMapping = new SpatialResourcePropertyMappingType()
                .identifierProperty("id")
                .nameProperty("name")
                .keepAttributes(false)
                .keepMissingOrNullValueAttributes(false);
        request.checks = new Checks();
        request.checks.expectedGeometryCount = 1;
        Preview result = service.preview("ogc", json.getBytes(StandardCharsets.UTF_8), request);
        Assertions.assertEquals("EPSG:4326", result.outputCrs);
        Assertions.assertEquals(1, result.rows.size());
        List<?> features = (List<?>) result.featureCollection.get("features");
        Assertions.assertEquals(1, features.size());
        Object geometry = ((Map<?, ?>) features.get(0)).get("geometry");
        Assertions.assertEquals(
                "Point", new ObjectMapper().valueToTree(geometry).path("type").asText());
        Assertions.assertTrue(result.findings.stream()
                .anyMatch(f -> f.category().equals("GEOMETRY_COUNT") && f.code().equals("CHECKED_OK")));
    }

    @Test
    @DisplayName("Test outlier compares historical range and does not block import")
    void testOutlierComparesHistoricalRangeAndDoesNotBlockImport() throws Exception {
        PreviewRequest request = request();
        Reference reference = new Reference();
        reference.minimum = 1d;
        reference.maximum = 3d;
        Preview result = service.preview(
                "stats",
                "ags;datum;wert\n001;2025-01-01;1\n001;2025-02-01;2\n001;2025-03-01;2\n001;2025-04-01;3\n001;2025-05-01;100\n"
                        .getBytes(StandardCharsets.UTF_8),
                request,
                reference);
        AnalysisModels.Finding hint = result.findings.stream()
                .filter(f -> f.code().equals("OUTLIER"))
                .findFirst()
                .orElseThrow();
        Assertions.assertEquals("WARNING", hint.severity());
        Assertions.assertTrue(hint.reference().contains("Existing value range"));
        Assertions.assertEquals(6, hint.sourcePosition().row());
        Assertions.assertEquals(1, hint.count());
    }

    @Test
    @DisplayName("Test geometry checks include features beyond preview limit without repair")
    void testGeometryChecksIncludeFeaturesBeyondPreviewLimitWithoutRepair() throws Exception {
        String json =
                "{\"type\":\"FeatureCollection\",\"features\":[{\"type\":\"Feature\",\"properties\":{\"id\":\"001\",\"name\":\"Nord\"},\"geometry\":{\"type\":\"Point\",\"coordinates\":[7,51]}},{\"type\":\"Feature\",\"properties\":{\"id\":\"002\",\"name\":\"Zweifelhaft\"},\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[[[200,0],[202,2],[200,2],[202,0],[200,0]]]}}]}";
        PreviewRequest request = new PreviewRequest();
        request.converter = new ConverterDefinitionType()
                .name("OGC API - Features")
                .mimeType("application/geo+json")
                .encoding("UTF-8")
                .parameters(new ArrayList<>());
        request.spatialPropertyMapping = new SpatialResourcePropertyMappingType()
                .identifierProperty("id")
                .nameProperty("name")
                .keepAttributes(false)
                .keepMissingOrNullValueAttributes(false);
        request.limit = 1;
        Preview result = service.preview("geometry", json.getBytes(StandardCharsets.UTF_8), request);
        Assertions.assertEquals(1, result.rows.size());
        Assertions.assertTrue(result.truncated);
        Assertions.assertEquals(2, result.checkedRows);
        Assertions.assertTrue(result.findings.stream()
                .anyMatch(f ->
                        f.code().equals("CRS_COORDINATE_RANGE") && f.severity().equals("DECISION")));
        Assertions.assertTrue(result.findings.stream()
                .anyMatch(f -> f.code().equals("INVALID_CONVERTED_GEOMETRY")
                        && f.sourcePosition().row() == 2));
        Assertions.assertTrue(result.findings.stream()
                .anyMatch(f -> f.code().equals("CONVERTED_COORDINATE_RANGE")
                        && f.sourcePosition().row() == 2));
    }

    @Test
    @DisplayName("Test WFS cannot request unapproved external schemas")
    void testWfsCannotRequestUnapprovedExternalSchemas() {
        ConverterDefinitionType definition = new ConverterDefinitionType()
                .name("WFS_v1")
                .mimeType("application/xml")
                .encoding("UTF-8")
                .schema("http://schemas.opengis.net/wfs/1.0.0/wfs.xsd")
                .parameters(new ArrayList<>());
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> inspector.inspect(
                        "<FeatureCollection xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xsi:schemaLocation=\"ns http://127.0.0.1/schema.xsd\"/>"
                                .getBytes(StandardCharsets.UTF_8),
                        definition));
        Assertions.assertThrows(
                AnalysisRejectedException.class,
                () -> inspector.inspect(
                        "<?xml version=\"1.0\" encoding=\"UTF-16\"?><!DOCTYPE x [<!ENTITY secret SYSTEM 'file:///never-read'>]><x>&secret;</x>"
                                .getBytes(StandardCharsets.UTF_16),
                        definition));
        Assertions.assertThrows(
                AnalysisRejectedException.class,
                () -> inspector.inspect(
                        "<?xml version=\"1.0\" encoding=\"UTF-16\"?><x xmlns:a=\"http://www.w3.org/2001/XMLSchema-instance\" a:schemaLocation=\"ns http://example.invalid/schema.xsd\"/>"
                                .getBytes(StandardCharsets.UTF_16),
                        definition));
    }

    @Test
    @DisplayName("Test Excel date text key decimal and formula have import parity")
    void testExcelDateTextKeyDecimalAndFormulaHaveImportParity() throws Exception {
        byte[] source =
                getClass().getResourceAsStream("/iso-timeseries.xlsx").readAllBytes();
        PreviewRequest request = request();
        request.converter.setMimeType("application/excel-spreadsheet");
        request.converter
                .getParameters()
                .add(new ParameterValueType().name("Worksheet").value("Data"));
        AnalysisModels.Document document = inspector.inspect(source, request.converter);
        Assertions.assertEquals(2, document.structures.size());
        Assertions.assertEquals("001", document.sampleRows.get(0).values().get("ags"));
        Assertions.assertEquals(
                "2025-01-01", document.sampleRows.get(0).values().get("datum"));
        Assertions.assertEquals("C2*2", document.sampleRows.get(0).values().get("berechnet"));
        Preview result = service.preview("excel", source, request);
        Assertions.assertEquals(2, result.rows.size());
        Assertions.assertEquals(
                12.1f,
                ((IndicatorValue) result.rows.get(0).converted())
                        .getTimeSeriesValueList()
                        .get(0)
                        .getValue());
        Assertions.assertTrue(result.findings.stream().anyMatch(f -> f.code().equals("FORMULA_UNEVALUATED")));
        request.indicatorPropertyMapping.getTimeseriesMappings().get(0).setIndicatorValueProperty("berechnet");
        Preview formula = service.preview("formula", source, request);
        Assertions.assertTrue(formula.findings.stream().anyMatch(f -> f.code().equals("CONVERSION_FAILED")));
    }

    @Test
    @DisplayName("Test shapefile uses existing reader CRS and converted geometries")
    void testShapefileUsesExistingReaderCrsAndConvertedGeometries() throws Exception {
        byte[] source =
                getClass().getResourceAsStream("/shape-utm32.zip").readAllBytes();
        PreviewRequest request = new PreviewRequest();
        request.converter = new ConverterDefinitionType()
                .name("Shapefile (ZIP-Ordner mit .shp, .dbf, .prj)")
                .mimeType("application/zip")
                .encoding("UTF-8")
                .parameters(new ArrayList<>(
                        List.of(new ParameterValueType().name("CRS").value("EPSG:25832"))));
        request.spatialPropertyMapping = new SpatialResourcePropertyMappingType()
                .identifierProperty("gebiet")
                .nameProperty("name")
                .keepAttributes(false)
                .keepMissingOrNullValueAttributes(false);
        AnalysisModels.Document document = inspector.inspect(source, request.converter);
        Assertions.assertEquals("EPSG:25832", document.crs);
        Assertions.assertEquals(6, document.sourceRows.size());
        Preview result = service.preview("shape", source, request);
        Assertions.assertEquals(6, result.rows.size());
        Assertions.assertEquals(6, ((List<?>) result.featureCollection.get("features")).size());
        Assertions.assertTrue(
                result.rows.stream().allMatch(row -> !row.sourcePositions().isEmpty()));
    }

    @Test
    @DisplayName("Test shapefile without index is readable and yields sample rows")
    void testShapefileWithoutIndexIsReadableAndYieldsSampleRows() throws Exception {
        byte[] source = getClass()
                .getResourceAsStream("/shape-missing-shx.zip")
                .readAllBytes();
        ConverterDefinitionType definition = new ConverterDefinitionType()
                .name("Shapefile (ZIP-Ordner mit .shp, .dbf, .prj)")
                .mimeType("application/zip")
                .encoding("UTF-8")
                .parameters(new ArrayList<>());
        try (AnalysisModels.Document document = inspector.inspect(source, definition)) {
            Assertions.assertFalse(document.sampleRows.isEmpty());
        }
    }

    @Test
    @DisplayName("Test schema free WFS response supports actual preview")
    void testSchemaFreeWfsResponseSupportsActualPreview() throws Exception {
        byte[] source = getClass()
                .getResourceAsStream("/getWfs100FeatureResponseTest.xml")
                .readAllBytes();
        PreviewRequest request = new PreviewRequest();
        request.converter = new ConverterDefinitionType()
                .name("WFS_v1")
                .mimeType("application/xml")
                .encoding("UTF-8")
                .schema("http://schemas.opengis.net/wfs/1.0.0/wfs.xsd")
                .parameters(new ArrayList<>(
                        List.of(new ParameterValueType().name("CRS").value("EPSG:25832"))));
        request.spatialPropertyMapping = new SpatialResourcePropertyMappingType()
                .identifierProperty("Baublock_ID")
                .nameProperty("Baublock_ID")
                .keepAttributes(false)
                .keepMissingOrNullValueAttributes(false);
        Preview result = service.preview("wfs", source, request);
        Assertions.assertEquals(3, result.rows.size());
        Assertions.assertEquals(3, ((List<?>) result.featureCollection.get("features")).size());
    }

    @Test
    @DisplayName("Test preview with a schema-free WFS 1.1 response")
    void testSchemaFreeWfs11ResponseSupportsActualPreview() throws Exception {
        byte[] source =
                getClass().getResourceAsStream("/wfs11-response.gml").readAllBytes();
        PreviewRequest request = new PreviewRequest();
        request.converter = new ConverterDefinitionType()
                .name("WFS_v1")
                .mimeType("application/xml")
                .encoding("UTF-8")
                .schema("http://schemas.opengis.net/wfs/1.1.0/wfs.xsd")
                .parameters(new ArrayList<>(
                        List.of(new ParameterValueType().name("CRS").value("EPSG:4326"))));
        request.spatialPropertyMapping = new SpatialResourcePropertyMappingType()
                .identifierProperty("gebiet")
                .nameProperty("name")
                .keepAttributes(false)
                .keepMissingOrNullValueAttributes(false);
        Preview result = service.preview("wfs11", source, request);
        Assertions.assertEquals(6, result.rows.size());
        Assertions.assertEquals(6, ((List<?>) result.featureCollection.get("features")).size());
    }
}
