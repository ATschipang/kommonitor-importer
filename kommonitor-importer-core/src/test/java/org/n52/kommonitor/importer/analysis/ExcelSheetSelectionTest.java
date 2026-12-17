package org.n52.kommonitor.importer.analysis;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.n52.kommonitor.importer.converter.TableConverter_indicator;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.entities.IndicatorValue;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.IndicatorPropertyMappingType;
import org.n52.kommonitor.models.ParameterValueType;
import org.n52.kommonitor.models.TimeseriesMappingType;

public class ExcelSheetSelectionTest {

    @Test
    @DisplayName("Test actual converter uses selected sheet")
    void testActualConverterUsesSelectedSheet() throws Exception {
        byte[] bytes;
        try (XSSFWorkbook workbook = new XSSFWorkbook();
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            for (String name : List.of("First", "Second")) {
                XSSFSheet sheet = workbook.createSheet(name);
                XSSFRow head = sheet.createRow(0);
                head.createCell(0).setCellValue("key");
                head.createCell(1).setCellValue("value");
                XSSFRow row = sheet.createRow(1);
                row.createCell(0).setCellValue(name.equals("First") ? "001" : "002");
                row.createCell(1).setCellValue(name.equals("First") ? 1 : 7);
            }
            workbook.write(output);
            bytes = output.toByteArray();
        }
        GeometryHelper geometry = new GeometryHelper();
        geometry.afterPropertiesSet();
        TableConverter_indicator converter =
                new TableConverter_indicator(new FeatureDecoder(geometry, new ImportMonitor()));
        converter.afterPropertiesSet();
        ConverterDefinitionType definition = new ConverterDefinitionType()
                .name(converter.getName())
                .mimeType("application/excel-spreadsheet")
                .encoding("UTF-8")
                .parameters(new ArrayList<>(
                        List.of(new ParameterValueType().name("Worksheet").value("Second"))));
        IndicatorPropertyMappingType mapping = new IndicatorPropertyMappingType()
                .spatialReferenceKeyProperty("key")
                .keepMissingOrNullValueIndicator(false)
                .timeseriesMappings(List.of(new TimeseriesMappingType()
                        .indicatorValueProperty("value")
                        .timestamp(LocalDate.of(2025, 1, 1))));
        List<IndicatorValue> values =
                converter.convertIndicators(definition, new Dataset<>(new ByteArrayInputStream(bytes)), mapping);
        Assertions.assertEquals("002", values.get(0).getSpatialReferenceKey());
        Assertions.assertEquals(
                7f, values.get(0).getTimeSeriesValueList().get(0).getValue());
    }
}
