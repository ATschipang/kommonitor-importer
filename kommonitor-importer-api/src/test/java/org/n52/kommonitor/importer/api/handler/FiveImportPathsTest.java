package org.n52.kommonitor.importer.api.handler;

import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.Serializable;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.n52.kommonitor.datamanagement.api.client.GeoresourcesApi;
import org.n52.kommonitor.datamanagement.api.client.IndicatorsApi;
import org.n52.kommonitor.datamanagement.api.client.SpatialUnitsApi;
import org.n52.kommonitor.importer.api.GeoresourcesApiController;
import org.n52.kommonitor.importer.api.IndicatorsApiController;
import org.n52.kommonitor.importer.api.SpatialUnitsApiController;
import org.n52.kommonitor.importer.api.exceptions.ImportException;
import org.n52.kommonitor.importer.converter.ConverterRepository;
import org.n52.kommonitor.importer.converter.GeoJsonConverter;
import org.n52.kommonitor.importer.decoder.DecoderConfig;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.io.datasource.DataSourceRetrieverRepository;
import org.n52.kommonitor.importer.io.datasource.InlineTextRetriever;
import org.n52.kommonitor.importer.utils.EntityValidator;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.DataSourceDefinitionType;
import org.n52.kommonitor.models.GeoresourcePOSTInputType;
import org.n52.kommonitor.models.ImportGeoresourcePOSTInputType;
import org.n52.kommonitor.models.ImportResponseType;
import org.n52.kommonitor.models.ImportSpatialUnitPOSTInputType;
import org.n52.kommonitor.models.IndicatorOverviewType;
import org.n52.kommonitor.models.IndicatorPropertyMappingType;
import org.n52.kommonitor.models.ParameterValueType;
import org.n52.kommonitor.models.SpatialResourcePropertyMappingType;
import org.n52.kommonitor.models.SpatialUnitPOSTInputType;
import org.n52.kommonitor.models.TimeseriesMappingType;
import org.n52.kommonitor.models.UpdateGeoresourcePOSTInputType;
import org.n52.kommonitor.models.UpdateIndicatorPOSTInputType;
import org.n52.kommonitor.models.UpdateSpatialUnitPOSTInputType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Existing controllers, dispatch, retriever, converter and final validator. All writers are mocks. */
public class FiveImportPathsTest {

    private final ObjectMapper mapper =
            JsonMapper.builder().findAndAddModules().build();
    private SpatialUnitsApiController spatialController;
    private GeoresourcesApiController geoController;
    private IndicatorsApiController indicatorController;
    private final Object spatialApi = mock(SpatialUnitsApi.class);
    private final Object geoApi = mock(GeoresourcesApi.class);
    private final Object indicatorApi = mock(IndicatorsApi.class);
    private ConverterDefinitionType definition;
    private DataSourceDefinitionType source;
    private SpatialResourcePropertyMappingType spatialMapping;

    @BeforeEach
    void setup() throws Exception {
        GeometryHelper geometry = new GeometryHelper();
        geometry.afterPropertiesSet();
        ImportMonitor monitor = new ImportMonitor();
        GeoJsonConverter converter = new GeoJsonConverter(new FeatureDecoder(geometry, monitor));
        converter.afterPropertiesSet();
        ConverterRepository converters = new ConverterRepository();
        ReflectionTestUtils.setField(converters, "converterList", List.of(converter));
        InlineTextRetriever retriever = new InlineTextRetriever();
        retriever.afterPropertiesSet();
        DataSourceRetrieverRepository retrievers = new DataSourceRetrieverRepository();
        ReflectionTestUtils.setField(retrievers, "retrieverList", List.of(retriever));
        List<AbstractRequestHandler<? extends Serializable>> handlers = List.of(
                new SpatialUnitImportHandler(),
                new SpatialUnitUpdateHandler(),
                new GeoresourceImportHandler(),
                new GeoresourceUpdateHandler(),
                new IndicatorUpdateHandler());
        for (AbstractRequestHandler<? extends Serializable> handler : handlers) {
            ReflectionTestUtils.setField(handler, "converterRepository", converters);
            ReflectionTestUtils.setField(handler, "retrieverRepository", retrievers);
            ReflectionTestUtils.setField(handler, "monitor", monitor);
            ReflectionTestUtils.setField(
                    handler, AbstractRequestHandler.class, "monitor", monitor, ImportMonitor.class);
            ReflectionTestUtils.setField(handler, "validator", new EntityValidator());
            ReflectionTestUtils.setField(
                    handler,
                    "apiClient",
                    handler instanceof IndicatorUpdateHandler
                            ? indicatorApi
                            : handler instanceof SpatialUnitImportHandler || handler instanceof SpatialUnitUpdateHandler
                                    ? spatialApi
                                    : geoApi);
            if (handler instanceof IndicatorUpdateHandler) {
                ReflectionTestUtils.setField(
                        handler, "decoderConfig", new DecoderConfig());
            }
        }
        RequestHandlerRepository handlerRepository = new RequestHandlerRepository();
        ReflectionTestUtils.setField(handlerRepository, "requestHandlerList", handlers);
        spatialController = new SpatialUnitsApiController(mapper, new MockHttpServletRequest());
        geoController = new GeoresourcesApiController(mapper, new MockHttpServletRequest());
        indicatorController = new IndicatorsApiController(mapper, new MockHttpServletRequest());
        for (Object controller : List.of(spatialController, geoController, indicatorController)) {
            ReflectionTestUtils.setField(controller, "requestHandlerRepository", handlerRepository);
        }
        definition = new ConverterDefinitionType()
                .name("GeoJSON")
                .mimeType("application/geo+json")
                .encoding("UTF-8")
                .parameters(List.of(new ParameterValueType().name("CRS").value("EPSG:4326")));
        source = new DataSourceDefinitionType()
                .type(DataSourceDefinitionType.TypeEnum.INLINE)
                .parameters(
                        List.of(
                                new ParameterValueType()
                                        .name("payload")
                                        .value(
                                                "{\"type\":\"FeatureCollection\",\"features\":[{\"type\":\"Feature\",\"properties\":{\"id\":\"001\",\"name\":\"Nord\",\"wert\":12.1,\"datum\":\"2025-01-01\"},\"geometry\":{\"type\":\"Point\",\"coordinates\":[7,51]}}]}")));
        spatialMapping = new SpatialResourcePropertyMappingType()
                .identifierProperty("id")
                .nameProperty("name")
                .keepAttributes(false)
                .keepMissingOrNullValueAttributes(false);
    }

    @AfterEach
    void noProductWrite() {
        verifyNoInteractions(spatialApi, geoApi, indicatorApi);
    }

    private <T> T roundtrip(T request, Class<T> type) throws Exception {
        return mapper.readValue(mapper.writeValueAsBytes(request), type);
    }

    private void converted(ResponseEntity<ImportResponseType> response) {
        Assertions.assertEquals(200, response.getStatusCode().value());
        Assertions.assertEquals(List.of("001"), response.getBody().getImportedFeatures());
        Assertions.assertTrue(response.getBody().getErrors().isEmpty());
        Assertions.assertNull(response.getBody().getUri());
    }

    @Test
    @DisplayName("Test create spatial unit dry run")
    void testCreateSpatialUnitDryRun() throws Exception {
        converted(spatialController.importSpatialUnit(roundtrip(
                new ImportSpatialUnitPOSTInputType()
                        .dryRun(true)
                        .converter(definition)
                        .dataSource(source)
                        .propertyMapping(spatialMapping)
                        .spatialUnitPostBody(new SpatialUnitPOSTInputType().spatialUnitLevel("matrix")),
                ImportSpatialUnitPOSTInputType.class)));
    }

    @Test
    @DisplayName("Test update spatial unit features dry run")
    void testUpdateSpatialUnitFeaturesDryRun() throws Exception {
        converted(spatialController.updateSpatialUnit(roundtrip(
                new UpdateSpatialUnitPOSTInputType()
                        .dryRun(true)
                        .converter(definition)
                        .dataSource(source)
                        .propertyMapping(spatialMapping)
                        .spatialUnitId("matrix"),
                UpdateSpatialUnitPOSTInputType.class)));
    }

    @Test
    @DisplayName("Test create georesource dry run")
    void testCreateGeoresourceDryRun() throws Exception {
        converted(geoController.importGeoresource(roundtrip(
                new ImportGeoresourcePOSTInputType()
                        .dryRun(true)
                        .converter(definition)
                        .dataSource(source)
                        .propertyMapping(spatialMapping)
                        .georesourcePostBody(new GeoresourcePOSTInputType().datasetName("matrix")),
                ImportGeoresourcePOSTInputType.class)));
    }

    @Test
    @DisplayName("Test update georesource features dry run")
    void testUpdateGeoresourceFeaturesDryRun() throws Exception {
        converted(geoController.updateGeoresource(roundtrip(
                new UpdateGeoresourcePOSTInputType()
                        .dryRun(true)
                        .converter(definition)
                        .dataSource(source)
                        .propertyMapping(spatialMapping)
                        .georesourceId("matrix"),
                UpdateGeoresourcePOSTInputType.class)));
    }

    @Test
    @DisplayName("Test update indicator values dry run")
    void testUpdateIndicatorValuesDryRun() throws Exception {
        IndicatorsApi api = (IndicatorsApi) indicatorApi;
        when(api.getIndicatorByIdWithHttpInfo("matrix")).thenReturn(ResponseEntity.ok(new IndicatorOverviewType()));
        IndicatorPropertyMappingType mapping = new IndicatorPropertyMappingType()
                .spatialReferenceKeyProperty("id")
                .keepMissingOrNullValueIndicator(false)
                .timeseriesMappings(List.of(new TimeseriesMappingType()
                        .indicatorValueProperty("wert")
                        .timestampProperty("datum")));
        converted(indicatorController.updateIndicator(roundtrip(
                new UpdateIndicatorPOSTInputType()
                        .dryRun(true)
                        .converter(definition)
                        .dataSource(source)
                        .propertyMapping(mapping)
                        .indicatorId("matrix"),
                UpdateIndicatorPOSTInputType.class)));
        verify(api).getIndicatorByIdWithHttpInfo("matrix");
        clearInvocations(api);
    }

    @Test
    @DisplayName("Test final dry run rejects same invalid name as preview")
    void testFinalDryRunRejectsSameInvalidNameAsPreview() {
        source.getParameters()
                .get(0)
                .setValue(source.getParameters().get(0).getValue().replace("Nord", ""));
        Assertions.assertThrows(
                ImportException.class,
                () -> geoController.updateGeoresource(new UpdateGeoresourcePOSTInputType()
                        .dryRun(true)
                        .converter(definition)
                        .dataSource(source)
                        .propertyMapping(spatialMapping)
                        .georesourceId("matrix")));
    }
}
