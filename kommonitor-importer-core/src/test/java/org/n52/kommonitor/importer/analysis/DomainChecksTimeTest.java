package org.n52.kommonitor.importer.analysis;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Checks;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Finding;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Preview;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.PreviewRequest;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Reference;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.n52.kommonitor.importer.converter.ConverterRepository;
import org.n52.kommonitor.importer.converter.TableConverter_indicator;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.IndicatorValue;
import org.n52.kommonitor.importer.entities.TimeseriesValue;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.IndicatorPropertyMappingType;
import org.n52.kommonitor.models.ParameterValueType;
import org.n52.kommonitor.models.TimeseriesMappingType;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

public class DomainChecksTimeTest {

    private PreviewService service;

    @BeforeEach
    void setup() throws Exception {
        GeometryHelper geometry = new GeometryHelper();
        geometry.afterPropertiesSet();
        ImportMonitor monitor = new ImportMonitor();
        TableConverter_indicator converter = new TableConverter_indicator(new FeatureDecoder(geometry, monitor));
        converter.afterPropertiesSet();
        ConverterRepository repository = mock(ConverterRepository.class);
        when(repository.getConverter(converter.getName())).thenReturn(Optional.of(converter));
        service = new PreviewService(
                repository,
                new SourceInspector(repository),
                monitor,
                JsonMapper.builder()
                        .findAndAddModules()
                        .build());
    }

    @Test
    @DisplayName("Test wide fixed timestamps expose missing February")
    void testWideFixedTimestampsExposeMissingFebruary() throws Exception {
        Preview result =
                preview("ags;januar;maerz\n001;10;30\n", fixed("januar", "2025-01-01"), fixed("maerz", "2025-03-01"));

        Assertions.assertEquals(List.of(day("2025-01-01"), day("2025-03-01")), timestamps(result));
        assertGap(result, 2);
    }

    @Test
    @DisplayName("Test empty timestamp property uses fixed timestamp like decoder")
    void testEmptyTimestampPropertyUsesFixedTimestampLikeDecoder() throws Exception {
        Preview result = preview(
                "ags;januar;februar\n001;10;20\n",
                fixed("januar", "2025-01-01").timestampProperty(""),
                fixed("februar", "2025-02-01"));

        Assertions.assertEquals(List.of(day("2025-01-01"), day("2025-02-01")), timestamps(result));
        assertContinuous(result);
    }

    @Test
    @DisplayName("Test interleaved date columns form one continuous series per key")
    void testInterleavedDateColumnsFormOneContinuousSeriesPerKey() throws Exception {
        Preview result = preview(
                "ags;datum1;wert1;datum2;wert2\n"
                        + "001;2025-01-01;10;2025-02-01;20\n"
                        + "001;2025-03-01;30;2025-04-01;40\n",
                column("wert1", "datum1"),
                column("wert2", "datum2"));

        Assertions.assertEquals(
                List.of(day("2025-01-01"), day("2025-02-01"), day("2025-03-01"), day("2025-04-01")),
                timestamps(result));
        assertContinuous(result);
    }

    @Test
    @DisplayName("Test gap across date columns is checked after collecting both mappings")
    void testGapAcrossDateColumnsIsCheckedAfterCollectingBothMappings() throws Exception {
        Preview result = preview(
                "ags;datum1;wert1;datum2;wert2\n001;2025-01-01;10;2025-03-01;30\n",
                column("wert1", "datum1"),
                column("wert2", "datum2"));

        Assertions.assertEquals(List.of(day("2025-01-01"), day("2025-03-01")), timestamps(result));
        assertGap(result, 2);
    }

    @Test
    @DisplayName("Test fixed and column timestamp contribute to the same gap check")
    void testFixedAndColumnTimestampContributeToTheSameGapCheck() throws Exception {
        Preview result = preview(
                "ags;januar;datum;wert\n001;10;2025-03-01;30\n",
                fixed("januar", "2025-01-01"),
                column("wert", "datum"));

        Assertions.assertEquals(List.of(day("2025-01-01"), day("2025-03-01")), timestamps(result));
        assertGap(result, 2);
    }

    @Test
    @DisplayName("Test timestamp property overrides fixed timestamp like decoder")
    void testTimestampPropertyOverridesFixedTimestampLikeDecoder() throws Exception {
        Preview result = preview(
                "ags;datum;wert;februar\n001;2025-01-01;10;20\n",
                column("wert", "datum").timestamp(day("2025-12-01")),
                fixed("februar", "2025-02-01"));

        Assertions.assertEquals(List.of(day("2025-01-01"), day("2025-02-01")), timestamps(result));
        assertContinuous(result);
    }

    @Test
    @DisplayName("Test duplicate across mappings is reported and converter retains both values")
    void testDuplicateAcrossMappingsIsReportedAndConverterRetainsBothValues() throws Exception {
        Preview result = preview(
                "ags;datum;wert;fest\n001;2025-01-01;10;20\n", column("wert", "datum"), fixed("fest", "2025-01-01"));

        Assertions.assertEquals(List.of(day("2025-01-01"), day("2025-01-01")), timestamps(result));
        Assertions.assertEquals(
                List.of(10f, 20f),
                values(result).stream()
                        .map(value -> (Float) value.getValue())
                        .sorted()
                        .toList());
        List<Finding> duplicates = findings(result, "DUPLICATE_KEY_TIME");
        Assertions.assertEquals(1, duplicates.size());
        Assertions.assertEquals(2, duplicates.get(0).sourcePosition().row());
        Assertions.assertEquals(1, findings(result, "CHECKED_OK").size());
        Assertions.assertTrue(findings(result, "TIME_GAP").isEmpty());
    }

    @Test
    @DisplayName("Test duplicate rows remain reported and are not removed from conversion")
    void testDuplicateRowsRemainReportedAndAreNotRemovedFromConversion() throws Exception {
        Preview result = preview("ags;datum;wert\n001;2025-01-01;10\n001;2025-01-01;20\n", column("wert", "datum"));

        Assertions.assertEquals(List.of(day("2025-01-01"), day("2025-01-01")), timestamps(result));
        Assertions.assertEquals(
                List.of(10f, 20f),
                values(result).stream()
                        .map(value -> (Float) value.getValue())
                        .sorted()
                        .toList());
        Assertions.assertEquals(1, findings(result, "DUPLICATE_KEY_TIME").size());
        Assertions.assertEquals(
                3,
                findings(result, "DUPLICATE_KEY_TIME").get(0).sourcePosition().row());
        Assertions.assertTrue(findings(result, "TIME_GAP").isEmpty());
    }

    @Test
    @DisplayName("Test timestamps from different keys do not fill each others gaps")
    void testTimestampsFromDifferentKeysDoNotFillEachOthersGaps() throws Exception {
        Preview result = preview(
                "ags;datum;wert\n001;2025-01-01;10\n002;2025-02-01;20\n001;2025-03-01;30\n", column("wert", "datum"));

        Assertions.assertEquals(2, result.rows.size());
        assertGap(result, 4);
    }

    private Preview preview(String csv, TimeseriesMappingType... mappings) throws Exception {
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
                .timeseriesMappings(List.of(mappings));
        request.checks = new Checks();
        request.checks.timeIntervalMonths = 1;
        Reference reference = new Reference();
        reference.intervalMonths = 1;
        reference.dates.put("001", new TreeSet<>(List.of(day("2025-01-01"))));
        Preview result = service.preview("time-regression", csv.getBytes(StandardCharsets.UTF_8), request, reference);
        Assertions.assertFalse(
                result.findings.stream().anyMatch(f -> f.severity().equals("ERROR")), result.findings.toString());
        return result;
    }

    private static TimeseriesMappingType fixed(String value, String timestamp) {
        return new TimeseriesMappingType().indicatorValueProperty(value).timestamp(day(timestamp));
    }

    private static TimeseriesMappingType column(String value, String timestamp) {
        return new TimeseriesMappingType().indicatorValueProperty(value).timestampProperty(timestamp);
    }

    private static LocalDate day(String timestamp) {
        return LocalDate.parse(timestamp);
    }

    private static List<TimeseriesValue<?>> values(Preview result) {
        return result.rows.stream()
                .map(row -> (IndicatorValue) row.converted())
                .flatMap(value -> value.getTimeSeriesValueList().stream())
                .toList();
    }

    private static List<LocalDate> timestamps(Preview result) {
        return values(result).stream()
                .map(TimeseriesValue::getTimestamp)
                .sorted()
                .toList();
    }

    private static List<Finding> findings(Preview result, String code) {
        return result.findings.stream()
                .filter(f -> f.category().equals("TIME_GAP") && f.code().equals(code))
                .toList();
    }

    private static void assertContinuous(Preview result) {
        Assertions.assertTrue(findings(result, "TIME_GAP").isEmpty(), result.findings.toString());
        Assertions.assertTrue(findings(result, "NOT_CHECKABLE").isEmpty(), result.findings.toString());
        Assertions.assertTrue(findings(result, "DUPLICATE_KEY_TIME").isEmpty(), result.findings.toString());
        Assertions.assertEquals(1, findings(result, "CHECKED_OK").size());
    }

    private static void assertGap(Preview result, long sourceRow) {
        List<Finding> gaps = findings(result, "TIME_GAP");
        Assertions.assertEquals(1, gaps.size(), result.findings.toString());
        Assertions.assertEquals(sourceRow, gaps.get(0).sourcePosition().row());
        Assertions.assertEquals("WARNING", gaps.get(0).severity());
        Assertions.assertTrue(findings(result, "NOT_CHECKABLE").isEmpty());
        Assertions.assertTrue(findings(result, "CHECKED_OK").isEmpty());
    }
}
