package org.n52.kommonitor.importer.converter;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.exceptions.ConverterException;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.IndicatorPropertyMappingType;
import org.n52.kommonitor.models.ParameterValueType;
import org.n52.kommonitor.models.SpatialResourcePropertyMappingType;
import org.n52.kommonitor.models.TimeseriesMappingType;

public class ConverterCleanupTest {

    private FeatureDecoder decoder() throws Exception {
        GeometryHelper geometry = new GeometryHelper();
        geometry.afterPropertiesSet();
        return new FeatureDecoder(geometry, new ImportMonitor());
    }

    private Set<Path> tempFiles(String prefix) throws IOException {
        Set<Path> files = new HashSet<>();
        try (Stream<Path> entries = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            entries.filter(p -> p.getFileName().toString().startsWith(prefix)).forEach(files::add);
        }
        return files;
    }

    @Test
    @DisplayName("Test failed shape cleanup after conversion keeps the converted resources")
    void testFailedShapeCleanupAfterConversionKeepsTheConvertedResources() throws Exception {
        ShapeConverter converter = new ShapeConverter(decoder()) {
            @Override
            public void cleanupExtracted(Path directory) throws IOException {
                super.cleanupExtracted(directory);
                throw new IOException("cleanup failed");
            }
        };
        converter.afterPropertiesSet();
        ConverterDefinitionType definition = new ConverterDefinitionType()
                .name(converter.getName())
                .mimeType("application/zip")
                .parameters(List.of(new ParameterValueType().name("CRS").value("EPSG:25832")));
        SpatialResourcePropertyMappingType mapping = new SpatialResourcePropertyMappingType()
                .identifierProperty("gebiet")
                .nameProperty("name")
                .keepAttributes(false)
                .keepMissingOrNullValueAttributes(false);
        byte[] bytes;
        try (InputStream input = getClass().getResourceAsStream("/shape-utm32.zip")) {
            bytes = input.readAllBytes();
        }
        Assertions.assertEquals(
                6,
                converter.convertSpatialResources(definition, new Dataset<>(new ByteArrayInputStream(bytes)), mapping)
                        .size());
    }

    @Test
    @DisplayName("Test sparse JSON object array is rejected before cells are materialized")
    void testSparseJsonObjectArrayIsRejectedBeforeCellsAreMaterialized() {
        StringBuilder json = new StringBuilder("[");
        for (int row = 0; row < 6000; row++) {
            if (row > 0) {
                json.append(',');
            }
            json.append("{\"c").append(row % 1000).append("\":1}");
        }
        json.append(']');
        JsonObjectArrayParser.FormatException failure = Assertions.assertThrows(
                JsonObjectArrayParser.FormatException.class,
                () -> JsonObjectArrayParser.parse(
                        new ByteArrayInputStream(json.toString().getBytes(StandardCharsets.UTF_8))));
        Assertions.assertTrue(failure.getMessage().contains("cells"), failure.getMessage());
    }

    @Test
    @DisplayName("Test unknown worksheet leaves no temporary CSV file")
    void testUnknownWorksheetLeavesNoTemporaryCsvFile() throws Exception {
        byte[] bytes;
        try (XSSFWorkbook workbook = new XSSFWorkbook();
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            XSSFSheet sheet = workbook.createSheet("First");
            XSSFRow head = sheet.createRow(0);
            head.createCell(0).setCellValue("key");
            head.createCell(1).setCellValue("value");
            workbook.write(output);
            bytes = output.toByteArray();
        }
        TableConverter_indicator converter = new TableConverter_indicator(decoder());
        converter.afterPropertiesSet();
        ConverterDefinitionType definition = new ConverterDefinitionType()
                .name(converter.getName())
                .mimeType("application/excel-spreadsheet")
                .encoding("UTF-8")
                .parameters(new ArrayList<>(
                        List.of(new ParameterValueType().name("Worksheet").value("Missing"))));
        IndicatorPropertyMappingType mapping = new IndicatorPropertyMappingType()
                .spatialReferenceKeyProperty("key")
                .keepMissingOrNullValueIndicator(false)
                .timeseriesMappings(List.of(new TimeseriesMappingType()
                        .indicatorValueProperty("value")
                        .timestamp(LocalDate.of(2025, 1, 1))));
        Set<Path> before = tempFiles("tmp-CSV-");
        Assertions.assertThrows(
                ConverterException.class,
                () -> converter.convertIndicators(definition, new Dataset<>(new ByteArrayInputStream(bytes)), mapping));
        Set<Path> after = tempFiles("tmp-CSV-");
        after.removeAll(before);
        Assertions.assertTrue(after.isEmpty(), after.toString());
    }
}
