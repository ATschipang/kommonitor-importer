package org.n52.kommonitor.importer.api.handler;

import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyList;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.n52.kommonitor.datamanagement.api.client.IndicatorsApi;
import org.n52.kommonitor.importer.api.encoder.IndicatorEncoder;
import org.n52.kommonitor.importer.calculator.IndicatorCalculator;
import org.n52.kommonitor.importer.converter.AbstractConverter;
import org.n52.kommonitor.importer.decoder.DecoderConfig;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.entities.IndicatorValue;
import org.n52.kommonitor.importer.entities.TimeseriesValue;
import org.n52.kommonitor.importer.exceptions.ImportParameterException;
import org.n52.kommonitor.importer.utils.EntityValidator;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.AggregationType;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.ImportResponseType;
import org.n52.kommonitor.models.IndicatorOverviewType;
import org.n52.kommonitor.models.IndicatorPUTInputType;
import org.n52.kommonitor.models.IndicatorPropertyMappingType;
import org.n52.kommonitor.models.UpdateIndicatorPOSTInputType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClientException;

public class AggregationUpdateHandlerTest {

    private IndicatorUpdateHandler handler;
    private AbstractConverter converter;
    private IndicatorsApi api;
    private IndicatorEncoder encoder;
    private ImportMonitor monitor;
    private IndicatorCalculator calculator;

    @BeforeEach
    void setup() throws Exception {
        handler = new IndicatorUpdateHandler();
        handler.validator = new EntityValidator();
        converter = mock(AbstractConverter.class);
        api = mock(IndicatorsApi.class);
        encoder = mock(IndicatorEncoder.class);
        monitor = new ImportMonitor();
        calculator = spy(new IndicatorCalculator());
        ReflectionTestUtils.setField(handler, "apiClient", api);
        ReflectionTestUtils.setField(handler, "encoder", encoder);
        ReflectionTestUtils.setField(handler, "monitor", monitor);
        ReflectionTestUtils.setField(handler, "indicatorCalculator", calculator);
        ReflectionTestUtils.setField(handler, "decoderConfig", new DecoderConfig());
        when(api.getIndicatorByIdWithHttpInfo(anyString())).thenReturn(ResponseEntity.ok(new IndicatorOverviewType()));
        when(converter.convertIndicators(any(), any(), any(), anyList()))
                .thenReturn(List.of(new IndicatorValue(
                        "001",
                        List.of(new TimeseriesValue<>(2f, LocalDate.of(2024, 12, 31))),
                        Map.of("parent", "010"))));
        when(encoder.encode(any(UpdateIndicatorPOSTInputType.class), anyList()))
                .thenAnswer(i -> ((UpdateIndicatorPOSTInputType) i.getArgument(0)).getIndicatorPutBody());
        when(encoder.encode(any(IndicatorPUTInputType.class), anyList())).thenAnswer(i -> i.getArgument(0));
        when(api.updateIndicatorAsBodyWithHttpInfo(anyString(), any()))
                .thenReturn(ResponseEntity.ok().header("location", "/synthetic").build());
    }

    private IndicatorPUTInputType body(String unit) {
        return new IndicatorPUTInputType()
                .applicableSpatialUnit(unit)
                .permissions(List.of())
                .ownerId("owner")
                .isPublic(false);
    }

    private UpdateIndicatorPOSTInputType request(boolean dry) {
        return new UpdateIndicatorPOSTInputType()
                .indicatorId("indicator")
                .indicatorPutBody(body("base"))
                .dryRun(dry)
                .propertyMapping(new IndicatorPropertyMappingType().keepMissingOrNullValueIndicator(false))
                .aggregations(List.of(new AggregationType()
                        .aggregateFunction(AggregationType.AggregateFunctionEnum.SUM)
                        .spatialReferenceKeyProperty("parent")
                        .indicatorPutBody(body("upper"))));
    }

    @Test
    @DisplayName("Test duplicate definitions are rejected before conversion or write")
    void testDuplicateDefinitionsAreRejectedBeforeConversionOrWrite() throws Exception {
        UpdateIndicatorPOSTInputType request = request(false);
        request.aggregations(List.of(
                request.getAggregations().get(0), request.getAggregations().get(0)));
        Assertions.assertThrows(
                ImportParameterException.class,
                () -> handler.handleRequestForType(
                        request, converter, new ConverterDefinitionType(), new Dataset<>("unused")));
        verify(converter, never()).convertIndicators(any(), any(), any(), anyList());
        verifyNoInteractions(api, encoder, calculator);
    }

    @Test
    @DisplayName("Test dry run calculates existing aggregate without encoding or writing")
    void testDryRunCalculatesExistingAggregateWithoutEncodingOrWriting() throws Exception {
        UpdateIndicatorPOSTInputType request = request(true);
        ImportResponseType result = handler.handleRequestForType(
                request, converter, new ConverterDefinitionType(), new Dataset<>("unused"));
        Assertions.assertEquals(List.of("001"), result.getImportedFeatures());
        Assertions.assertEquals("upper", result.getImportedAggregations().get(0).getSpatialUnit());
        Assertions.assertEquals(
                List.of("010"), result.getImportedAggregations().get(0).getImportedFeatures());
        verifyNoInteractions(encoder);
        verify(api, never()).updateIndicatorAsBodyWithHttpInfo(anyString(), any());
        verify(calculator).aggregate(anyList(), eq(AggregationType.AggregateFunctionEnum.SUM), eq("parent"));
    }

    @Test
    @DisplayName("Test commit with failed aggregate keeps base result and monitor error without retry")
    void testCommitWithFailedAggregateKeepsBaseResultAndMonitorErrorWithoutRetry() throws Exception {
        UpdateIndicatorPOSTInputType request = request(false);
        when(api.updateIndicatorAsBodyWithHttpInfo(
                        eq("indicator"), argThat(b -> "upper".equals(b.getApplicableSpatialUnit()))))
                .thenThrow(new RestClientException("synthetic unavailable outcome"));
        ImportResponseType result = handler.handleRequestForType(
                request, converter, new ConverterDefinitionType(), new Dataset<>("unused"));
        Assertions.assertEquals(List.of("001"), result.getImportedFeatures());
        Assertions.assertTrue(result.getImportedAggregations().isEmpty());
        Assertions.assertTrue(monitor.getErrorMessages().stream().anyMatch(s -> s.contains("upper")));
        verify(api, times(2)).updateIndicatorAsBodyWithHttpInfo(eq("indicator"), any());
    }

    @Test
    @DisplayName("Test calculation failure is reported as aggregation error")
    void testCalculationFailureIsReportedAsAggregationError() throws Exception {
        doThrow(new ImportParameterException("synthetic calculation rejection"))
                .when(calculator)
                .aggregate(anyList(), any(), anyString());
        ImportResponseType result = handler.handleRequestForType(
                request(true), converter, new ConverterDefinitionType(), new Dataset<>("unused"));
        Assertions.assertTrue(result.getImportedAggregations().isEmpty());
        Assertions.assertFalse(monitor.getFailedAggregations().isEmpty());
        verifyNoInteractions(encoder);
        verify(api, never()).updateIndicatorAsBodyWithHttpInfo(anyString(), any());
    }
}
