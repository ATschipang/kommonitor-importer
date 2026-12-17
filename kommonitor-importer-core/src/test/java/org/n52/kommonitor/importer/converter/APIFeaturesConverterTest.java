package org.n52.kommonitor.importer.converter;

import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.n52.kommonitor.importer.decoder.DecoderConfig;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.entities.IndicatorValue;
import org.n52.kommonitor.importer.io.datasource.APIFeaturesRetriever;
import org.n52.kommonitor.importer.io.http.HttpHelper;
import org.n52.kommonitor.importer.io.http.HttpSourcePolicy;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.*;

import tools.jackson.databind.json.JsonMapper;

import java.util.Collections;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

/**
 * @author <a href="mailto:s.drost@52north.org">Sebastian Drost</a>
 */
public class APIFeaturesConverterTest extends GeoJsonConverterTest{

    @Test
    @DisplayName("Test materialized paged snapshot has file parity")
    void testMaterializedPagedSnapshotHasFileParity() throws Exception {
        HttpHelper helper = Mockito.mock(HttpHelper.class);
        String first =
                "{\"type\":\"FeatureCollection\",\"features\":[{\"type\":\"Feature\",\"id\":\"one\",\"geometry\":{\"type\":\"Point\",\"coordinates\":[7,51]},\"properties\":{\"ID\":\"001\",\"value\":12}}],\"links\":[{\"rel\":\"next\",\"type\":\"application/geo+json\",\"href\":\"?page=2\"}]}";
        String last = first.replace("\"001\"", "\"002\"")
                .replace("\"one\"", "\"two\"")
                .replace("12}", "13}");
        last = last.substring(0, last.indexOf(",\"links\"")) + "}";
        Mockito.when(helper.executeHttpGetRequest(
                        ArgumentMatchers.any(HttpGet.class),
                        ArgumentMatchers.any(HttpSourcePolicy.RequestBudget.class)))
                .thenReturn(
                        first.getBytes(StandardCharsets.UTF_8),
                        last.getBytes(StandardCharsets.UTF_8));
        DataSourceDefinitionType source = new DataSourceDefinitionType(
                        DataSourceDefinitionType.TypeEnum.OGCAPI_FEATURES)
                .parameters(List.of(
                        new ParameterValueType("url", "https://example.test/collections/test"),
                        new ParameterValueType("bboxType", "literal"),
                        new ParameterValueType("bbox", "6,50,8,52")));
        Dataset<InputStream> retrieved =
                new APIFeaturesRetriever(helper).retrieveDataset(source);
        byte[] snapshot = retrieved.getData().readAllBytes();
        GeometryHelper geometry = new GeometryHelper();
        geometry.afterPropertiesSet();
        APIFeaturesConverter local = new APIFeaturesConverter(new FeatureDecoder(geometry, new ImportMonitor()));
        local.afterPropertiesSet();
        Assertions.assertTrue(
                local.getSupportedDatasources().contains("FILE"));
        ConverterDefinitionType definition = new ConverterDefinitionType()
                .name(local.getName())
                .mimeType("application/geo+json")
                .encoding("UTF-8")
                .parameters(List.of());
        IndicatorPropertyMappingType mapping = new IndicatorPropertyMappingType()
                .spatialReferenceKeyProperty("ID")
                .keepMissingOrNullValueIndicator(false)
                .timeseriesMappings(List.of(new TimeseriesMappingType()
                        .indicatorValueProperty("value")
                        .timestamp(LocalDate.of(2025, 1, 1))));
        List<IndicatorValue> direct = local.convertIndicators(
                definition,
                new Dataset<>(new ByteArrayInputStream(snapshot)),
                mapping);
        Path file = Files.createTempFile("ogc-snapshot-", ".json");
        try {
            Files.write(file, snapshot);
            List<IndicatorValue> fromFile = local.convertIndicators(
                    definition, new Dataset<>(file.toFile()), mapping);
            JsonMapper mapper = JsonMapper.builder()
                    .findAndAddModules()
                    .build();
            Assertions.assertEquals(mapper.valueToTree(direct), mapper.valueToTree(fromFile));
            Assertions.assertEquals(2, fromFile.size());
            Assertions.assertArrayEquals(snapshot, Files.readAllBytes(file));
        } finally {
            Files.deleteIfExists(file);
        }
        Mockito.verify(helper, Mockito.times(2))
                .executeHttpGetRequest(
                        ArgumentMatchers.any(HttpGet.class),
                        ArgumentMatchers.any(
                                HttpSourcePolicy.RequestBudget.class));
    }

    @BeforeAll
    static void init() throws Exception {
        GeometryHelper geomHelper = new GeometryHelper();
        geomHelper.afterPropertiesSet();
        ImportMonitor monitor = new ImportMonitor();
        DecoderConfig config = new DecoderConfig();
        converter = new APIFeaturesConverter(new FeatureDecoder(geomHelper, monitor, config));

        convDef = new ConverterDefinitionType();
        convDef.setMimeType(MIME_TYPE);
        convDef.setEncoding(ENCODING);
        ParameterValueType param = new ParameterValueType();
        convDef.setParameters(Collections.singletonList(param));

        spatialResourcePropertyMapping = new SpatialResourcePropertyMappingType();
        spatialResourcePropertyMapping.setIdentifierProperty("baublock_id");
        spatialResourcePropertyMapping.setNameProperty("baublock_name");
        spatialResourcePropertyMapping.setKeepMissingOrNullValueAttributes(false);
    }

}
