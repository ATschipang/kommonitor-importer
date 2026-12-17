package org.n52.kommonitor.importer.io.datasource;

import org.apache.commons.io.IOUtils;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.geotools.feature.FeatureCollection;
import org.geotools.geojson.feature.FeatureJSON;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.n52.kommonitor.datamanagement.api.client.SpatialUnitsApi;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.exceptions.DataSourceRetrieverException;
import org.n52.kommonitor.importer.exceptions.ImportParameterException;
import org.n52.kommonitor.importer.io.http.HttpHelper;
import org.n52.kommonitor.importer.io.http.HttpSourcePolicy;
import org.n52.kommonitor.models.DataSourceDefinitionType;
import org.n52.kommonitor.models.ParameterValueType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClientException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.mockito.ArgumentMatchers.argThat;

/**
 * @author <a href="mailto:j.speckamp@52north.org">Sebastian Drost</a>
 */
public class APIFeaturesRetrieverTest {

    private static final String URL = "https://test-api.de/test/v1/collections/test/items";

    @Test
    @DisplayName("Test retrieve HTTP dataset")
    void testRetrieveHttpDataset() throws DataSourceRetrieverException, IOException, ImportParameterException {
        InputStream input = ClassLoader.getSystemResourceAsStream("./ogc-api-response-test.json");
        HttpHelper httpHelper = Mockito.mock(HttpHelper.class);

        Mockito.when(httpHelper.executeHttpGetRequest(
                        argThat(r -> r.getAuthority().getHostName().equals("test-api.de")
                                && r.getPath().equals("/test/v1/collections/test/items?limit=200&f=json&bbox=6.909098920295065%2C51.24069410819487%2C7.038505820439525%2C51.30733176596053")),
                        Mockito.any(HttpSourcePolicy.RequestBudget.class)))
                .thenReturn(IOUtils.toByteArray(input));

        APIFeaturesRetriever retriever = new APIFeaturesRetriever(httpHelper);
        DataSourceDefinitionType dataSourceDefinition = createDataSourceDefinition();

        Dataset<InputStream> dataset = retriever.retrieveDataset(dataSourceDefinition);
        FeatureCollection fc = new FeatureJSON().readFeatureCollection(dataset.getData());

        Assertions.assertFalse(fc.isEmpty());
        Assertions.assertEquals(2, fc.size());
    }


    @Test
    @DisplayName("Test rejects unbounded paging")
    void testRejectsUnboundedPaging() throws Exception {
        HttpHelper helper = Mockito.mock(HttpHelper.class);
        byte[] next =
                "{\"type\":\"FeatureCollection\",\"features\":[],\"links\":[{\"rel\":\"next\",\"type\":\"application/geo+json\",\"href\":\"https://test-api.de/next\"}]}"
                        .getBytes();
        byte[] last = "{\"type\":\"FeatureCollection\",\"features\":[],\"links\":[]}".getBytes();
        AtomicInteger count = new AtomicInteger();
        Mockito.when(helper.executeHttpGetRequest(
                        Mockito.any(HttpGet.class),
                        Mockito.any(HttpSourcePolicy.RequestBudget.class)))
                .thenAnswer(call -> count.incrementAndGet() < 11
                        ? new String(next)
                                .replace("/next", "/next" + count.get())
                                .getBytes()
                        : last);
        HttpSourcePolicy policy = new HttpSourcePolicy();
        policy.setRestricted(true);
        APIFeaturesRetriever retriever = new APIFeaturesRetriever(helper);
        ReflectionTestUtils.setField(retriever, "sourcePolicy", policy);
        Assertions.assertThrows(DataSourceRetrieverException.class,
                () -> retriever.retrieveDataset(createDataSourceDefinition()));
        Assertions.assertEquals(10, count.get());
    }

    @Test
    @DisplayName("Test unrestricted import follows all pages")
    void testUnrestrictedImportFollowsAllPages() throws Exception {
        HttpHelper helper = Mockito.mock(HttpHelper.class);
        byte[] next =
                "{\"type\":\"FeatureCollection\",\"features\":[],\"links\":[{\"rel\":\"next\",\"type\":\"application/geo+json\",\"href\":\"https://test-api.de/next\"}]}"
                        .getBytes();
        byte[] last = "{\"type\":\"FeatureCollection\",\"features\":[],\"links\":[]}".getBytes();
        AtomicInteger count = new AtomicInteger();
        Mockito.when(helper.executeHttpGetRequest(
                        Mockito.any(HttpGet.class),
                        Mockito.any(HttpSourcePolicy.RequestBudget.class)))
                .thenAnswer(call -> count.incrementAndGet() < 15
                        ? new String(next)
                                .replace("/next", "/next" + count.get())
                                .getBytes()
                        : last);
        Assertions.assertNotNull(new APIFeaturesRetriever(helper)
                .retrieveDataset(createDataSourceDefinition()));
        Assertions.assertEquals(15, count.get());
    }

    @Test
    @DisplayName("Test rejects invalid mandatory filters before transport")
    void testRejectsInvalidMandatoryFiltersBeforeTransport() throws Exception {
        for (String parameter : List.of("url", "bbox", "bboxType")) {
            HttpHelper helper = Mockito.mock(HttpHelper.class);
            DataSourceDefinitionType definition = createDataSourceDefinition();
            definition.getParameters().removeIf(p -> p.getName().equals(parameter));
            Assertions.assertThrows(
                    ImportParameterException.class, () -> new APIFeaturesRetriever(helper).retrieveDataset(definition));
            Mockito.verifyNoInteractions(helper);
        }
        for (String bbox : List.of(
                "",
                "0,0,1",
                "0,0,NaN,1",
                "0,0,Infinity,1",
                "2,0,1,1",
                "0,2,1,1",
                "-181,0,1,1",
                "0,-91,1,1",
                "0,0,181,1",
                "0,0,1,91",
                "0,0,0,1")) {
            HttpHelper helper = Mockito.mock(HttpHelper.class);
            DataSourceDefinitionType definition = createDataSourceDefinition();
            definition.getParameters().stream()
                    .filter(p -> p.getName().equals("bbox"))
                    .findFirst()
                    .orElseThrow()
                    .setValue(bbox);
            Assertions.assertThrows(
                    ImportParameterException.class,
                    () -> new APIFeaturesRetriever(helper).retrieveDataset(definition),
                    bbox);
            Mockito.verifyNoInteractions(helper);
        }
        for (String type : List.of("", "other", "REF")) {
            HttpHelper helper = Mockito.mock(HttpHelper.class);
            DataSourceDefinitionType definition = createDataSourceDefinition();
            definition.getParameters().stream()
                    .filter(p -> p.getName().equals("bboxType"))
                    .findFirst()
                    .orElseThrow()
                    .setValue(type);
            Assertions.assertThrows(
                    ImportParameterException.class, () -> new APIFeaturesRetriever(helper).retrieveDataset(definition));
            Mockito.verifyNoInteractions(helper);
        }
    }

    @Test
    @DisplayName("Test rejects invalid collection and unavailable references before transport")
    void testRejectsInvalidCollectionAndUnavailableReferencesBeforeTransport() throws Exception {
        for (String url : List.of(
                "",
                "not a uri",
                "ftp://example.test/collections/a",
                "https://example.test/collections/",
                "https://example.test/",
                "https://user:password@example.test/collections/a",
                "https://example.test/collections/a?x=1")) {
            HttpHelper helper = Mockito.mock(HttpHelper.class);
            DataSourceDefinitionType definition = createDataSourceDefinition();
            definition.getParameters().stream()
                    .filter(p -> p.getName().equals("url"))
                    .findFirst()
                    .orElseThrow()
                    .setValue(url);
            Assertions.assertThrows(
                    ImportParameterException.class, () -> new APIFeaturesRetriever(helper).retrieveDataset(definition));
            Mockito.verifyNoInteractions(helper);
        }
        HttpHelper helper = Mockito.mock(HttpHelper.class);
        DataSourceDefinitionType definition = createDataSourceDefinition();
        definition.getParameters().stream()
                .filter(p -> p.getName().equals("bboxType"))
                .findFirst()
                .orElseThrow()
                .setValue("ref");
        definition.getParameters().stream()
                .filter(p -> p.getName().equals("bbox"))
                .findFirst()
                .orElseThrow()
                .setValue("synthetic-reference");
        SpatialUnitsApi api = Mockito.mock(SpatialUnitsApi.class);
        Mockito.when(api.getAllSpatialUnitFeaturesById("synthetic-reference", "original"))
                .thenThrow(new RestClientException("unavailable"));
        APIFeaturesRetriever retriever = new APIFeaturesRetriever(helper);
        ReflectionTestUtils.setField(retriever, "apiClient", api);
        Assertions.assertThrows(ImportParameterException.class, () -> retriever.retrieveDataset(definition));
        Mockito.verifyNoInteractions(helper);
    }

    @Test
    @DisplayName("Test reference geometry filters exactly and empty reference stops retrieval")
    void testReferenceGeometryFiltersExactlyAndEmptyReferenceStopsRetrieval() throws Exception {
        SpatialUnitsApi api = Mockito.mock(SpatialUnitsApi.class);
        HttpHelper helper = Mockito.mock(HttpHelper.class);
        APIFeaturesRetriever retriever = new APIFeaturesRetriever(helper);
        ReflectionTestUtils.setField(retriever, "apiClient", api);
        DataSourceDefinitionType definition = createDataSourceDefinition();
        definition.getParameters().stream()
                .filter(p -> p.getName().equals("bboxType"))
                .findFirst()
                .orElseThrow()
                .setValue("ref");
        definition.getParameters().stream()
                .filter(p -> p.getName().equals("bbox"))
                .findFirst()
                .orElseThrow()
                .setValue("synthetic-reference");
        String reference =
                "{\"type\":\"FeatureCollection\",\"features\":[{\"type\":\"Feature\",\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[[[6,50],[8,50],[6,52],[6,50]]]},\"properties\":{\"id\":\"reference\"}}]}";
        Mockito.when(api.getAllSpatialUnitFeaturesById("synthetic-reference", "original"))
                .thenReturn(reference.getBytes(StandardCharsets.UTF_8));
        String points =
                "{\"type\":\"FeatureCollection\",\"features\":[{\"type\":\"Feature\",\"id\":\"inside\",\"geometry\":{\"type\":\"Point\",\"coordinates\":[6.5,50.5]},\"properties\":{}},{\"type\":\"Feature\",\"id\":\"outside\",\"geometry\":{\"type\":\"Point\",\"coordinates\":[7.5,51.5]},\"properties\":{}}]}";
        Mockito.when(helper.executeHttpGetRequest(
                        Mockito.any(HttpGet.class),
                        Mockito.any(HttpSourcePolicy.RequestBudget.class)))
                .thenReturn(points.getBytes(StandardCharsets.UTF_8));
        JsonNode result = new ObjectMapper()
                .readTree(retriever.retrieveDataset(definition).getData());
        Assertions.assertEquals(1, result.path("features").size());
        Assertions.assertEquals(
                "inside", result.path("features").get(0).path("id").asText());
        Mockito.verify(helper)
                .executeHttpGetRequest(
                        argThat(request -> request.getRequestUri().contains("bbox=6.0%2C50.0%2C8.0%2C52.0")),
                        Mockito.any(HttpSourcePolicy.RequestBudget.class));
        Mockito.reset(helper);
        for (String invalid : List.of("{\"type\":\"FeatureCollection\",\"features\":[]}", "invalid json")) {
            Mockito.when(api.getAllSpatialUnitFeaturesById("synthetic-reference", "original"))
                    .thenReturn(invalid.getBytes(StandardCharsets.UTF_8));
            Assertions.assertThrows(ImportParameterException.class, () -> retriever.retrieveDataset(definition));
            Mockito.verifyNoInteractions(helper);
        }
    }

    @Test
    @DisplayName("Test repeated next page is rejected")
    void testRepeatedNextPageIsRejected() throws Exception {
        HttpHelper helper = Mockito.mock(HttpHelper.class);
        byte[] page =
                "{\"type\":\"FeatureCollection\",\"features\":[],\"links\":[{\"rel\":\"next\",\"type\":\"application/geo+json\",\"href\":\"https://test-api.de/cycle\"}]}"
                        .getBytes(StandardCharsets.UTF_8);
        Mockito.when(helper.executeHttpGetRequest(
                        Mockito.any(HttpGet.class),
                        Mockito.any(HttpSourcePolicy.RequestBudget.class)))
                .thenReturn(page);
        Assertions.assertThrows(DataSourceRetrieverException.class, () -> new APIFeaturesRetriever(helper)
                .retrieveDataset(createDataSourceDefinition()));
        Mockito.verify(helper, Mockito.times(2))
                .executeHttpGetRequest(
                        Mockito.any(HttpGet.class),
                        Mockito.any(HttpSourcePolicy.RequestBudget.class));
    }

    private DataSourceDefinitionType createDataSourceDefinition() {
        DataSourceDefinitionType dataSourceDefinition = new DataSourceDefinitionType(DataSourceDefinitionType.TypeEnum.HTTP);

        List<ParameterValueType> parameterList = new LinkedList<>();
        parameterList.add(new ParameterValueType("url", URL));
        parameterList.add(new ParameterValueType("bbox", "6.909098920295065,51.24069410819487,7.038505820439525,51.30733176596053"));
        parameterList.add(new ParameterValueType("bboxType", "literal"));
        dataSourceDefinition.setParameters(parameterList);
        return dataSourceDefinition;
    }

}
