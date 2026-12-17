package org.n52.kommonitor.importer.analysis;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Preview;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.PreviewRequest;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Reference;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.n52.kommonitor.importer.converter.ConverterRepository;
import org.n52.kommonitor.importer.converter.TableConverter_indicator;
import org.n52.kommonitor.importer.decoder.DecoderConfig;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.IndicatorValue;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.ClassificationTypeEnum;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.IndicatorPropertyMappingType;
import org.n52.kommonitor.models.ParameterValueType;
import org.n52.kommonitor.models.TimeseriesMappingType;

import tools.jackson.databind.json.JsonMapper;

public class GenericValuePreviewTest {

    @Test
    @DisplayName("Test qualitative preview preserves categories and selected date format")
    void testQualitativePreviewPreservesCategoriesAndSelectedDateFormat() throws Exception {
        Preview result = preview(ClassificationTypeEnum.QUALITATIVE, "hoch");
        IndicatorValue value = (IndicatorValue) result.rows.get(0).converted();
        Assertions.assertEquals("hoch", value.getTimeSeriesValueList().get(0).getValue());
        Assertions.assertEquals(
                LocalDate.of(2026, 11, 17),
                value.getTimeSeriesValueList().get(0).getTimestamp());
        Assertions.assertTrue(
                result.findings.stream().noneMatch(f -> f.severity().equals("ERROR")));
    }

    @Test
    @DisplayName("Test quantitative preview preserves decimal values and selected date format")
    void testQuantitativePreviewPreservesDecimalValuesAndSelectedDateFormat() throws Exception {
        Preview result = preview(ClassificationTypeEnum.QUANTITATIVE, "12,5");
        IndicatorValue value = (IndicatorValue) result.rows.get(0).converted();
        Assertions.assertEquals(12.5f, value.getTimeSeriesValueList().get(0).getValue());
        Assertions.assertEquals(
                LocalDate.of(2026, 11, 17),
                value.getTimeSeriesValueList().get(0).getTimestamp());
        Assertions.assertTrue(
                result.findings.stream().noneMatch(f -> f.severity().equals("ERROR")));
    }

    private Preview preview(ClassificationTypeEnum classification, String raw) throws Exception {
        ImportMonitor monitor = new ImportMonitor();
        DecoderConfig config = new DecoderConfig();
        GeometryHelper geometry = new GeometryHelper();
        geometry.afterPropertiesSet();
        FeatureDecoder decoder = new FeatureDecoder(geometry, monitor, config);
        TableConverter_indicator converter = new TableConverter_indicator(decoder);
        converter.afterPropertiesSet();
        ConverterRepository repository = mock(ConverterRepository.class);
        when(repository.getConverter(converter.getName())).thenReturn(Optional.of(converter));
        PreviewService service = new PreviewService(
                repository,
                new SourceInspector(repository),
                monitor,
                JsonMapper.builder().findAndAddModules().build(),
                config);
        PreviewRequest request = new PreviewRequest();
        request.converter = new ConverterDefinitionType()
                .name(converter.getName())
                .mimeType("text/csv")
                .encoding("UTF-8")
                .encodingMethod(ConverterDefinitionType.EncodingMethodEnum.MANUAL)
                .parameters(List.of(
                        new ParameterValueType().name("Trennzeichen").value(";"),
                        new ParameterValueType().name("DateFormat").value("dd.MM.yyyy")));
        request.indicatorPropertyMapping = new IndicatorPropertyMappingType()
                .spatialReferenceKeyProperty("id")
                .keepMissingOrNullValueIndicator(false)
                .timeseriesMappings(List.of(new TimeseriesMappingType()
                        .indicatorValueProperty("value")
                        .timestampProperty("date")));
        Reference reference = new Reference();
        reference.classificationType = classification;
        reference.keys = Set.of("g1");
        return service.preview(
                "generic",
                ("id;date;value\ng1;17.11.2026;" + raw + "\n").getBytes(StandardCharsets.UTF_8),
                request,
                reference);
    }
}
