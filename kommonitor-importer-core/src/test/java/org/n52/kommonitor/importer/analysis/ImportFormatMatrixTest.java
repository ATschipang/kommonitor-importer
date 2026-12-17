package org.n52.kommonitor.importer.analysis;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Checks;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.PreviewRequest;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.n52.kommonitor.importer.converter.APIFeaturesConverter;
import org.n52.kommonitor.importer.converter.AbstractConverter;
import org.n52.kommonitor.importer.converter.ConverterRepository;
import org.n52.kommonitor.importer.converter.GeoJsonConverter;
import org.n52.kommonitor.importer.converter.ShapeConverter;
import org.n52.kommonitor.importer.converter.TableConverter_indicator;
import org.n52.kommonitor.importer.converter.TableConverter_latLon;
import org.n52.kommonitor.importer.converter.WFSv1Converter;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.entities.IndicatorValue;
import org.n52.kommonitor.importer.entities.SpatialResource;
import org.n52.kommonitor.importer.utils.EntityValidator;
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
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Real readers, decoder and final-conversion parity. No remote acquisition or writer. */
public class ImportFormatMatrixTest {

    private final ObjectMapper mapper =
            JsonMapper.builder().findAndAddModules().build();
    private ConverterRepository repository;
    private PreviewService previews;
    private SourceInspector inspector;
    private final EntityValidator validator = new EntityValidator();

    @BeforeEach
    void setup() throws Exception {
        GeometryHelper geometry = new GeometryHelper();
        geometry.afterPropertiesSet();
        ImportMonitor monitor = new ImportMonitor();
        FeatureDecoder decoder = new FeatureDecoder(geometry, monitor);
        repository = mock(ConverterRepository.class);
        for (AbstractConverter converter : List.of(
                new TableConverter_indicator(decoder),
                new TableConverter_latLon(decoder),
                new GeoJsonConverter(decoder),
                new APIFeaturesConverter(decoder),
                new ShapeConverter(decoder),
                new WFSv1Converter(decoder))) {
            converter.afterPropertiesSet();
            when(repository.getConverter(converter.getName())).thenReturn(Optional.of(converter));
        }
        inspector = new SourceInspector(repository);
        previews = new PreviewService(repository, inspector, monitor, mapper);
    }

    private ConverterDefinitionType definition(String name, String mime) {
        return new ConverterDefinitionType()
                .name(name)
                .mimeType(mime)
                .encoding("UTF-8")
                .encodingMethod(ConverterDefinitionType.EncodingMethodEnum.MANUAL)
                .parameters(new ArrayList<>(
                        List.of(new ParameterValueType().name("CRS").value("EPSG:4326"))));
    }

    private IndicatorPropertyMappingType indicator(String key, String value) {
        return new IndicatorPropertyMappingType()
                .spatialReferenceKeyProperty(key)
                .keepMissingOrNullValueIndicator(false)
                .timeseriesMappings(List.of(new TimeseriesMappingType()
                        .indicatorValueProperty(value)
                        .timestamp(LocalDate.of(2025, 1, 1))));
    }

    private SpatialResourcePropertyMappingType spatial(String key) {
        return new SpatialResourcePropertyMappingType()
                .identifierProperty(key)
                .nameProperty("name")
                .keepAttributes(false)
                .keepMissingOrNullValueAttributes(false);
    }

    private byte[] geojson(String name, String value) {
        return ("{\"type\":\"FeatureCollection\",\"features\":[{\"type\":\"Feature\",\"properties\":{\"id\":\"001\",\"name\":\""
                        + name + "\",\"wert\":\"" + value
                        + "\"},\"geometry\":{\"type\":\"Point\",\"coordinates\":[7,51]}}]}")
                .getBytes(StandardCharsets.UTF_8);
    }

    record Case(
            String label,
            byte[] bytes,
            ConverterDefinitionType definition,
            String key,
            String value,
            int count,
            boolean spatial) {}

    private List<Case> cases() throws Exception {
        ArrayList<ImportFormatMatrixTest.Case> cases = new ArrayList<Case>();
        byte[] csv = "id;name;wert;x;y\n001;Nord;12,1;7;51\n".getBytes(StandardCharsets.UTF_8);
        byte[] xlsx;
        try (XSSFWorkbook workbook = new XSSFWorkbook();
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            XSSFSheet sheet = workbook.createSheet("Data");
            XSSFRow header = sheet.createRow(0);
            XSSFRow row = sheet.createRow(1);
            String[] names = {"id", "name", "wert", "x", "y"};
            for (int i = 0; i < names.length; i++) {
                header.createCell(i).setCellValue(names[i]);
            }
            row.createCell(0).setCellValue("001");
            row.createCell(1).setCellValue("Nord");
            row.createCell(2).setCellValue(12.1);
            row.createCell(3).setCellValue(7);
            row.createCell(4).setCellValue(51);
            workbook.write(output);
            xlsx = output.toByteArray();
        }
        for (String mime : List.of(
                "text/csv",
                "application/excel-spreadsheet",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")) {
            for (String name : List.of("Tabelle_Zeitreihe_zu_Indikator", "Tabelle_XY_Koordinate_zu_Punkt")) {
                ConverterDefinitionType def = definition(name, mime);
                def.getParameters()
                        .add(new ParameterValueType().name("Trennzeichen").value(";"));
                def.getParameters()
                        .add(new ParameterValueType().name("Worksheet").value("Data"));
                def.getParameters()
                        .add(new ParameterValueType()
                                .name("X_Koordinatenspalte_Rechtswert")
                                .value("x"));
                def.getParameters()
                        .add(new ParameterValueType()
                                .name("Y_Koordinatenspalte_Hochwert")
                                .value("y"));
                cases.add(new Case(
                        mime + " " + name,
                        mime.equals("text/csv") ? csv : xlsx,
                        def,
                        "id",
                        "wert",
                        1,
                        name.contains("Koordinate")));
            }
        }
        for (String name : List.of("GeoJSON", "OGC API - Features")) {
            cases.add(new Case(
                    name, geojson("Nord", "12.1"), definition(name, "application/geo+json"), "id", "wert", 1, true));
        }
        ConverterDefinitionType shape = definition("Shapefile (ZIP-Ordner mit .shp, .dbf, .prj)", "application/zip");
        shape.getParameters().get(0).setValue("EPSG:25832");
        cases.add(new Case(
                "Shape",
                getClass().getResourceAsStream("/shape-utm32.zip").readAllBytes(),
                shape,
                "gebiet",
                "gebiet",
                6,
                true));
        ConverterDefinitionType wfs =
                definition("WFS_v1", "application/xml").schema("http://schemas.opengis.net/wfs/1.1.0/wfs.xsd");
        cases.add(new Case(
                "WFS 1.1",
                getClass().getResourceAsStream("/wfs11-response.gml").readAllBytes(),
                wfs,
                "gebiet",
                "gebiet",
                6,
                true));
        return cases;
    }

    @TestFactory
    @DisplayName("Test supported readers have preview and final conversion parity")
    Stream<DynamicTest> testSupportedReadersHavePreviewAndFinalConversionParity() throws Exception {
        return cases().stream().flatMap(c -> (c.spatial ? Stream.of(false, true) : Stream.of(false))
                .map(spatial -> DynamicTest.dynamicTest(c.label + (spatial ? " spatial" : " indicator"), () -> {
                    PreviewRequest request = new PreviewRequest();
                    request.converter =
                            mapper.readValue(mapper.writeValueAsBytes(c.definition), ConverterDefinitionType.class);
                    request.limit = 1;
                    request.checks = new Checks();
                    if (spatial) {
                        request.spatialPropertyMapping = spatial(c.key);
                        request.checks.expectedGeometryCount = c.count;
                    } else {
                        request.indicatorPropertyMapping = indicator(c.key, c.value);
                    }
                    Assertions.assertEquals(
                            c.count,
                            inspector
                                    .inspect(c.bytes, request.converter)
                                    .sourceRows
                                    .size());
                    AnalysisModels.Preview result = previews.preview(c.label, c.bytes, request);
                    Assertions.assertEquals(1, result.rows.size());
                    Assertions.assertEquals(c.count > 1, result.truncated);
                    Assertions.assertTrue(
                            result.findings.stream().noneMatch(f -> f.severity().equals("ERROR")),
                            result.findings.toString());
                    Assertions.assertFalse(result.rows.get(0).sourcePositions().isEmpty());
                    AbstractConverter converter =
                            repository.getConverter(c.definition.getName()).orElseThrow();
                    // Use an independent definition, since XLSX conversion rewrites its separator internally.
                    ConverterDefinitionType finalDef =
                            mapper.readValue(mapper.writeValueAsBytes(c.definition), ConverterDefinitionType.class);
                    if (spatial) {
                        List<SpatialResource> values = converter.convertSpatialResources(
                                finalDef,
                                new Dataset<>(new ByteArrayInputStream(c.bytes)),
                                request.spatialPropertyMapping);
                        Assertions.assertEquals(c.count, values.size());
                        Assertions.assertTrue(values.stream().allMatch(validator::isValid));
                        Assertions.assertEquals(
                                values.get(0).getId(),
                                ((Map<?, ?>) result.rows.get(0).converted()).get("id"));
                        Assertions.assertTrue(result.findings.stream()
                                .anyMatch(f -> f.category().equals("GEOMETRY_COUNT")
                                        && f.code().equals("CHECKED_OK")));
                    } else {
                        List<IndicatorValue> values = converter.convertIndicators(
                                finalDef,
                                new Dataset<>(new ByteArrayInputStream(c.bytes)),
                                request.indicatorPropertyMapping);
                        Assertions.assertEquals(c.count, values.size());
                        Assertions.assertTrue(values.stream().allMatch(v -> validator.isValid(v, false)));
                        IndicatorValue preview =
                                (IndicatorValue) result.rows.get(0).converted();
                        IndicatorValue actual = values.stream()
                                .filter(v -> v.getSpatialReferenceKey().equals(preview.getSpatialReferenceKey()))
                                .findFirst()
                                .orElseThrow();
                        Assertions.assertEquals(
                                actual.getTimeSeriesValueList().get(0).getValue(),
                                preview.getTimeSeriesValueList().get(0).getValue());
                        Assertions.assertEquals(
                                LocalDate.of(2025, 1, 1),
                                preview.getTimeSeriesValueList().get(0).getTimestamp());
                    }
                })));
    }

    @Test
    @DisplayName("Test preview flags spatial resources rejected by final handler validation")
    void testPreviewFlagsSpatialResourcesRejectedByFinalHandlerValidation() throws Exception {
        PreviewRequest request = new PreviewRequest();
        request.converter = definition("GeoJSON", "application/geo+json");
        request.spatialPropertyMapping = spatial("id");
        byte[] bytes = geojson("", "12");
        List<SpatialResource> converted = repository
                .getConverter("GeoJSON")
                .orElseThrow()
                .convertSpatialResources(
                        request.converter,
                        new Dataset<>(new ByteArrayInputStream(bytes)),
                        request.spatialPropertyMapping);
        Assertions.assertFalse(validator.isValid(converted.get(0)));
        AnalysisModels.Preview result = previews.preview("invalid-name", bytes, request);
        Assertions.assertTrue(result.findings.stream()
                .anyMatch(f -> f.code().equals("FINAL_VALIDATION_FAILED")
                        && f.severity().equals("WARNING")
                        && f.sourcePosition().row() == 1));
    }

    @Test
    @DisplayName("Test preview flags indicator null value rejected by final handler validation")
    void testPreviewFlagsIndicatorNullValueRejectedByFinalHandlerValidation() throws Exception {
        PreviewRequest request = new PreviewRequest();
        request.converter = definition("GeoJSON", "application/geo+json");
        request.indicatorPropertyMapping = indicator("id", "wert");
        byte[] bytes = geojson("Nord", "NaN");
        List<IndicatorValue> converted = repository
                .getConverter("GeoJSON")
                .orElseThrow()
                .convertIndicators(
                        request.converter,
                        new Dataset<>(new ByteArrayInputStream(bytes)),
                        request.indicatorPropertyMapping);
        Assertions.assertFalse(validator.isValid(converted.get(0), false));
        AnalysisModels.Preview result = previews.preview("invalid-value", bytes, request);
        Assertions.assertTrue(result.findings.stream()
                .anyMatch(f -> f.code().equals("FINAL_VALIDATION_FAILED")
                        && f.severity().equals("WARNING")));
    }

    @Test
    @DisplayName("Test final validation includes rows beyond displayed preview")
    void testFinalValidationIncludesRowsBeyondDisplayedPreview() throws Exception {
        PreviewRequest request = new PreviewRequest();
        request.converter = definition("GeoJSON", "application/geo+json");
        request.spatialPropertyMapping = spatial("id");
        request.limit = 1;
        JsonNode source = mapper.readTree(geojson("Nord", "12"));
        JsonNode invalid = mapper.readTree(geojson("", "13")).path("features").get(0);
        ((ObjectNode) invalid.path("properties")).put("id", "002");
        ((ArrayNode) source.path("features")).add(invalid);
        AnalysisModels.Preview result =
                previews.preview("hidden-invalid-name", mapper.writeValueAsBytes(source), request);
        Assertions.assertEquals(1, result.rows.size());
        Assertions.assertTrue(result.truncated);
        Assertions.assertTrue(result.findings.stream()
                .anyMatch(f -> f.code().equals("FINAL_VALIDATION_FAILED")
                        && f.sourcePosition().row() == 2));
    }

    @Test
    @DisplayName("Test explicitly allowed missing indicator retains final handler semantics")
    void testExplicitlyAllowedMissingIndicatorRetainsFinalHandlerSemantics() throws Exception {
        PreviewRequest request = new PreviewRequest();
        request.converter = definition("GeoJSON", "application/geo+json");
        request.indicatorPropertyMapping = indicator("id", "wert");
        request.indicatorPropertyMapping.setKeepMissingOrNullValueIndicator(true);
        AnalysisModels.Preview result = previews.preview("allowed-missing-value", geojson("Nord", "NaN"), request);
        Assertions.assertEquals(1, result.rows.size());
        Assertions.assertTrue(
                result.findings.stream().noneMatch(f -> f.severity().equals("ERROR")));
        Assertions.assertNull(((IndicatorValue) result.rows.get(0).converted())
                .getTimeSeriesValueList()
                .get(0)
                .getValue());
    }
}
