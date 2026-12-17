package org.n52.kommonitor.importer.analysis;

import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Checks;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.PreviewRequest;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Reference;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.n52.kommonitor.importer.converter.AbstractConverter;
import org.n52.kommonitor.importer.converter.AbstractTableConverter;
import org.n52.kommonitor.importer.converter.ConverterParameter;
import org.n52.kommonitor.importer.converter.ConverterRepository;
import org.n52.kommonitor.importer.converter.GeopackageConverter;
import org.n52.kommonitor.importer.converter.TableConverter_address_street_housenumber_city;
import org.n52.kommonitor.importer.converter.TableConverter_address_string;
import org.n52.kommonitor.importer.converter.TableConverter_address_structured;
import org.n52.kommonitor.importer.converter.TableConverter_indicator;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.entities.IndicatorValue;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.IndicatorPropertyMappingType;
import org.n52.kommonitor.models.ParameterValueType;
import org.n52.kommonitor.models.SpatialResourcePropertyMappingType;
import org.n52.kommonitor.models.TimeseriesMappingType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

public class ContractPreviewTest {

    ConverterRepository repository;
    FeatureDecoder decoder;
    SourceInspector inspector;
    PreviewService previews;

    @BeforeEach
    void setup() throws Exception {
        GeometryHelper geometry = new GeometryHelper();
        geometry.afterPropertiesSet();
        ImportMonitor monitor = new ImportMonitor();
        decoder = new FeatureDecoder(geometry, monitor);
        repository = mock(ConverterRepository.class);
        for (AbstractConverter converter :
                List.of(new TableConverter_indicator(decoder), new GeopackageConverter(decoder))) {
            register(converter);
        }
        inspector = new SourceInspector(repository);
        previews = new PreviewService(
                repository,
                inspector,
                monitor,
                JsonMapper.builder()
                        .findAndAddModules()
                        .build());
    }

    void register(AbstractConverter converter) {
        converter.afterPropertiesSet();
        when(repository.getConverter(converter.getName())).thenReturn(Optional.of(converter));
    }

    PreviewRequest request() {
        PreviewRequest request = new PreviewRequest();
        request.converter = new ConverterDefinitionType()
                .name("Tabelle_Zeitreihe_zu_Indikator")
                .mimeType("text/csv")
                .encoding("UTF-8")
                .encodingMethod(ConverterDefinitionType.EncodingMethodEnum.MANUAL)
                .parameters(new ArrayList<>(
                        List.of(new ParameterValueType().name("Trennzeichen").value(";"))));
        request.indicatorPropertyMapping = new IndicatorPropertyMappingType()
                .spatialReferenceKeyProperty("id")
                .keepMissingOrNullValueIndicator(false)
                .timeseriesMappings(List.of(new TimeseriesMappingType()
                        .indicatorValueProperty("value")
                        .timestampProperty("date")));
        return request;
    }

    @Test
    @DisplayName("Test full checks include unknown keys and historical outliers after sample")
    void testFullChecksIncludeUnknownKeysAndHistoricalOutliersAfterSample() throws Exception {
        StringBuilder csv = new StringBuilder("id;date;value\n");
        for (int i = 0; i < 1001; i++) {
            csv.append("001;2025-01-01;10\n");
        }
        csv.append("unknown;2025-01-01;100\n");
        Reference reference = new Reference();
        reference.keys = Set.of("001");
        reference.minimum = 5d;
        reference.maximum = 15d;
        reference.dates.put("001", Set.of(LocalDate.parse("2025-01-01"), LocalDate.parse("2024-01-01")));
        PreviewRequest request = request();
        request.limit = 1;
        request.checks = new Checks();
        request.checks.referenceKeys = List.of("unknown");
        AnalysisModels.Preview preview =
                previews.preview("full", csv.toString().getBytes(StandardCharsets.UTF_8), request, reference);
        Assertions.assertEquals(1002, preview.checkedRows);
        Assertions.assertFalse(
                preview.findings.stream().anyMatch(f -> f.severity().equals("ERROR")));
        for (String category : List.of("KEY", "OUTLIER", "TIME_GAP")) {
            AnalysisModels.Finding finding = preview.findings.stream()
                    .filter(f -> f.category().equals(category) && f.severity().equals("WARNING"))
                    .findFirst()
                    .orElseThrow();
            Assertions.assertEquals("FULL", finding.scope());
            Assertions.assertTrue(finding.count() > 0);
            Assertions.assertNotNull(finding.thresholdNote());
            Assertions.assertTrue(finding.examples().size() <= 5);
        }
        Assertions.assertEquals(
                1003,
                preview.findings.stream()
                        .filter(f -> f.code().equals("OUTLIER"))
                        .findFirst()
                        .orElseThrow()
                        .examples()
                        .get(0)
                        .row());
    }

    @Test
    @DisplayName("Test only no assignable key blocks and domain key remains warning")
    void testOnlyNoAssignableKeyBlocksAndDomainKeyRemainsWarning() throws Exception {
        Reference reference = new Reference();
        reference.keys = Set.of("known");
        AnalysisModels.Preview preview =
                previews.preview("none", "id;date;value\nunknown;2025-01-01;10\n".getBytes(), request(), reference);
        Assertions.assertTrue(preview.findings.stream()
                .anyMatch(f ->
                        f.code().equals("NO_ASSIGNABLE_KEY") && f.severity().equals("ERROR")));
        Assertions.assertTrue(preview.findings.stream()
                .filter(f -> f.category().equals("KEY"))
                .allMatch(f -> f.severity().equals("WARNING") || f.severity().equals("NOTE")));
    }

    @Test
    @DisplayName("Test individual invalid record does not block valid rest")
    void testIndividualInvalidRecordDoesNotBlockValidRest() throws Exception {
        AnalysisModels.Preview preview = previews.preview(
                "invalid", "id;date;value\n001;2025-01-01;10\n002;invalid;bad\n".getBytes(), request());
        Assertions.assertFalse(
                preview.findings.stream().anyMatch(f -> f.severity().equals("ERROR")), preview.findings.toString());
        Assertions.assertTrue(
                preview.findings.stream().anyMatch(f -> f.severity().equals("WARNING")));
    }

    @Test
    @DisplayName("Test confirmed German date uses same decoder in preview and final import")
    void testConfirmedGermanDateUsesSameDecoderInPreviewAndFinalImport() throws Exception {
        byte[] csv = "id;date;value\n001;1.2.2025;12,5\n".getBytes();
        PreviewRequest request = request();
        Assertions.assertThrows(
                DateTimeParseException.class,
                () -> FeatureDecoder.parsePropertyValueAsDate("1.2.2025"));
        request.converter
                .getParameters()
                .add(new ParameterValueType().name("DateFormat").value("d.M.yyyy"));
        AnalysisModels.Preview preview = previews.preview("date", csv, request);
        IndicatorValue actual = (IndicatorValue) preview.rows.get(0).converted();
        List<IndicatorValue> imported = repository
                .getConverter(request.converter.getName())
                .orElseThrow()
                .convertIndicators(
                        request.converter,
                        new Dataset<>(new ByteArrayInputStream(csv)),
                        request.indicatorPropertyMapping);
        Assertions.assertEquals(
                LocalDate.of(2025, 2, 1), actual.getTimeSeriesValueList().get(0).getTimestamp());
        Assertions.assertEquals(
                actual.getTimeSeriesValueList().get(0).getTimestamp(),
                imported.get(0).getTimeSeriesValueList().get(0).getTimestamp());
        Assertions.assertThrows(
                DateTimeParseException.class,
                () -> FeatureDecoder.parsePropertyValueAsDate("31.2.2025", "d.M.yyyy"));
        Assertions.assertThrows(
                DateTimeParseException.class,
                () -> FeatureDecoder.parsePropertyValueAsDate("1.2.2025"));
    }

    @Test
    @DisplayName("Test address preview never reaches HTTP transport with negative control")
    void testAddressPreviewNeverReachesHttpTransportWithNegativeControl() throws Exception {
        TableConverter_address_string address = new TableConverter_address_string(decoder);
        register(address);
        ClientHttpRequestFactory factory = mock(ClientHttpRequestFactory.class);
        when(factory.createRequest(any(), any())).thenThrow(new IOException("HTTP forbidden in test"));
        RestTemplate template = new RestTemplate(factory);
        ReflectionTestUtils.setField(
                address, AbstractTableConverter.class, "restTemplate", template, RestTemplate.class);
        PreviewRequest request = new PreviewRequest();
        request.converter = new ConverterDefinitionType()
                .name(address.getName())
                .mimeType("text/csv")
                .encoding("UTF-8")
                .parameters(new ArrayList<>(List.of(
                        new ParameterValueType().name("Trennzeichen").value(";"),
                        new ParameterValueType().name("Adresse_Spaltenname").value("address"))));
        request.spatialPropertyMapping = new SpatialResourcePropertyMappingType()
                .identifierProperty("id")
                .nameProperty("name")
                .keepAttributes(false)
                .keepMissingOrNullValueAttributes(false);
        byte[] csv = "id;name;address\n001;Rathaus;Münster, Prinzipalmarkt 1\n".getBytes(StandardCharsets.UTF_8);
        AnalysisModels.Preview preview = previews.preview("address", csv, request);
        Assertions.assertEquals(1, preview.rows.size());
        Assertions.assertTrue(preview.findings.stream().anyMatch(f -> f.code().equals("GEOCODING_SKIPPED")));
        verifyNoInteractions(factory);
        Assertions.assertThrows(
                Exception.class,
                () -> address.convertSpatialResources(
                        request.converter,
                        new Dataset<>(new ByteArrayInputStream(csv)),
                        request.spatialPropertyMapping));
        verify(factory).createRequest(any(), any());
    }

    @Test
    @DisplayName("Test all three address converters return tabular geocoding skipped without transport")
    void testAllThreeAddressConvertersReturnTabularGeocodingSkippedWithoutTransport() throws Exception {
        for (AbstractTableConverter address : List.of(
                new TableConverter_address_string(decoder),
                new TableConverter_address_structured(decoder),
                new TableConverter_address_street_housenumber_city(decoder))) {
            register(address);
            ClientHttpRequestFactory factory = mock(ClientHttpRequestFactory.class);
            ReflectionTestUtils.setField(
                    address,
                    AbstractTableConverter.class,
                    "restTemplate",
                    new RestTemplate(factory),
                    RestTemplate.class);
            PreviewRequest request = new PreviewRequest();
            request.converter = new ConverterDefinitionType()
                    .name(address.getName())
                    .mimeType("text/csv")
                    .encoding("UTF-8")
                    .parameters(new ArrayList<>(List.of(
                            new ParameterValueType().name("Trennzeichen").value(";"))));
            for (ConverterParameter parameter : address.getConverterParameters()) {
                if (parameter.isMandatory()) {
                    request.converter
                            .getParameters()
                            .add(new ParameterValueType()
                                    .name(parameter.getName())
                                    .value("address"));
                }
            }
            request.spatialPropertyMapping = new SpatialResourcePropertyMappingType()
                    .identifierProperty("id")
                    .nameProperty("name")
                    .keepAttributes(false)
                    .keepMissingOrNullValueAttributes(false);
            AnalysisModels.Preview preview = previews.preview(
                    address.getName(),
                    "id;name;address\n001;Rathaus;Prinzipalmarkt 1 Münster\n".getBytes(StandardCharsets.UTF_8),
                    request);
            Assertions.assertEquals(1, preview.rows.size(), address.getName());
            Assertions.assertTrue(
                    preview.findings.stream()
                            .anyMatch(f -> f.code().equals("GEOCODING_SKIPPED")
                                    && f.severity().equals("NOTE")),
                    address.getName());
            Assertions.assertNull(((Map<?, ?>) preview.rows.get(0).converted()).get("geometry"));
            Assertions.assertTrue(((List<?>) preview.featureCollection.get("features")).isEmpty());
            verifyNoInteractions(factory);
        }
    }

    @Test
    @DisplayName("Test GeoPackage uses existing converter reader and layer")
    void testGeoPackageUsesExistingConverterReaderAndLayer() throws Exception {
        ConverterDefinitionType definition = new ConverterDefinitionType()
                .name("Geopackage (*.gpkg)")
                .mimeType("application/geopackage+sqlite3")
                .parameters(new ArrayList<>());
        byte[] bytes = getClass().getResourceAsStream("/features-test.gpkg").readAllBytes();
        try (AnalysisModels.Document doc = inspector.inspect(bytes, definition)) {
            Assertions.assertTrue(doc.structures.get(0).rowCount() > 0);
            Assertions.assertFalse(doc.sampleRows.isEmpty());
        }
        definition.getParameters().add(new ParameterValueType().name("Layer").value("missing-layer"));
        Assertions.assertThrows(Exception.class, () -> inspector.inspect(bytes, definition));
    }
}
