package org.n52.kommonitor.importer.analysis;

import static org.n52.kommonitor.importer.analysis.AnalysisModels.Document;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Suggestion;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

public class StructureAnalyzerTest {

    private JsonNode analyze(String csv) throws Exception {
        Document result = new StructureAnalyzer()
                .analyze(csv.getBytes(StandardCharsets.UTF_8), "text/csv", null, null, null, null);
        return new ObjectMapper().valueToTree(result);
    }

    @Test
    @DisplayName("Test preserves leading zero keys and physical positions")
    void testPreservesLeadingZeroKeysAndPhysicalPositions() throws Exception {
        JsonNode result = analyze("ags;datum;wert\n001;2025-01-01;12\n\n002;2025-02-01;14\n");
        Assertions.assertEquals(";", result.path("separator").asText());
        Assertions.assertEquals(
                "001",
                result.path("sampleRows").get(0).path("values").path("ags").asText());
        Assertions.assertEquals(
                4,
                result.path("sampleRows")
                        .get(1)
                        .path("sourcePosition")
                        .path("row")
                        .asInt());
        Assertions.assertTrue(result.path("suggestions").toString().contains("KEY"));
    }

    @Test
    @DisplayName("Test quoted separators do not become columns")
    void testQuotedSeparatorsDoNotBecomeColumns() throws Exception {
        JsonNode result = analyze("id;name;value\n01;\"Nord;West\";3\n");
        Assertions.assertEquals(
                3, result.path("structures").get(0).path("columns").size());
        Assertions.assertEquals(
                "Nord;West",
                result.path("sampleRows").get(0).path("values").path("name").asText());
    }

    @Test
    @DisplayName("Test transliterated key is not a value suggestion in CSV")
    void testTransliteratedKeyIsNotAValueSuggestionInCsv() throws Exception {
        byte[] source =
                "gebietsschluessel;datum;wert\n001;2025-01-01;12\n002;2025-02-01;14\n".getBytes(StandardCharsets.UTF_8);
        try (Document result = new StructureAnalyzer().analyze(source, "text/csv", "UTF-8", null, null, null)) {
            assertTransliteratedKeySuggestions(result);
        }
    }

    @Test
    @DisplayName("Test transliterated key is not a value suggestion in XLSX")
    void testTransliteratedKeyIsNotAValueSuggestionInXlsx() throws Exception {
        byte[] source;
        try (XSSFWorkbook workbook = new XSSFWorkbook();
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            XSSFSheet sheet = workbook.createSheet("Data");
            XSSFRow header = sheet.createRow(0);
            List<String> columns = List.of("gebietsschluessel", "datum", "wert");
            for (int index = 0; index < columns.size(); index++) {
                header.createCell(index).setCellValue(columns.get(index));
            }
            XSSFRow row = sheet.createRow(1);
            row.createCell(0).setCellValue("001");
            row.createCell(1).setCellValue("2025-01-01");
            row.createCell(2).setCellValue(12);
            workbook.write(output);
            source = output.toByteArray();
        }
        try (Document result = new StructureAnalyzer()
                .analyze(
                        source,
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        "UTF-8",
                        null,
                        null,
                        null)) {
            assertTransliteratedKeySuggestions(result);
        }
    }

    private void assertTransliteratedKeySuggestions(Document result) {
        Assertions.assertEquals(
                List.of("gebietsschluessel"),
                result.suggestions.stream()
                        .filter(suggestion -> suggestion.role().equals("KEY"))
                        .map(Suggestion::column)
                        .toList());
        Assertions.assertEquals(
                List.of("wert"),
                result.suggestions.stream()
                        .filter(suggestion -> suggestion.role().equals("VALUE"))
                        .map(Suggestion::column)
                        .toList());
        Assertions.assertEquals(
                List.of("datum"),
                result.suggestions.stream()
                        .filter(suggestion -> suggestion.role().equals("TIME"))
                        .map(Suggestion::column)
                        .toList());
        Assertions.assertEquals("001", result.sampleRows.get(0).values().get("gebietsschluessel"));
    }
}
