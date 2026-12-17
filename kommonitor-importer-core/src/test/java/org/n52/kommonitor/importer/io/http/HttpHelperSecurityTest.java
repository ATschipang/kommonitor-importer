package org.n52.kommonitor.importer.io.http;

import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.HttpClientResponseHandler;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.http.io.entity.InputStreamEntity;
import org.apache.hc.core5.http.message.BasicClassicHttpResponse;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.n52.kommonitor.importer.analysis.AnalysisBudget;
import org.n52.kommonitor.importer.exceptions.WebSourceFetchException;
import org.n52.kommonitor.importer.io.datasource.APIFeaturesRetriever;
import org.n52.kommonitor.importer.io.datasource.HttpRetriever;
import org.n52.kommonitor.models.DataSourceDefinitionType;
import org.n52.kommonitor.models.ParameterValueType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

public class HttpHelperSecurityTest {

    @Test
    @DisplayName("Test analysis never follows redirect even when operator allows several")
    void testAnalysisNeverFollowsRedirectEvenWhenOperatorAllowsSeveral() throws Exception {
        CloseableHttpClient client = mock(CloseableHttpClient.class);
        AtomicInteger calls = new AtomicInteger();
        HttpSourcePolicy p = policy();
        p.setMaxRedirects(10);
        answer(client, request -> {
            calls.incrementAndGet();
            BasicClassicHttpResponse r = response(302, new byte[0]);
            r.setHeader("Location", "/redirected");
            return r;
        });
        try (AnalysisBudget budget = new AnalysisBudget(120000)) {
            Assertions.assertThrows(IOException.class, () -> new HttpHelper(client, p).executeHttpGetRequest(SOURCE));
        }
        Assertions.assertEquals(1, calls.get());
    }

    private static final String SOURCE = "http://93.184.216.34/source";

    private HttpSourcePolicy policy() {
        HttpSourcePolicy p = new HttpSourcePolicy();
        p.setRestricted(true);
        p.setAllowedHosts(List.of("93.184.216.34", "127.0.0.1"));
        return p;
    }

    @Test
    @DisplayName("Test unrestricted policy keeps existing source behavior")
    void testUnrestrictedPolicyKeepsExistingSourceBehavior() throws Exception {
        CloseableHttpClient client = mock(CloseableHttpClient.class);
        AtomicInteger calls = new AtomicInteger();
        answer(client, request -> {
            if (calls.incrementAndGet() <= 5) {
                BasicClassicHttpResponse r = response(302, new byte[0]);
                r.setHeader("Location", "/again" + calls.get());
                return r;
            }
            return response(200, new byte[30 * 1024 * 1024]);
        });
        byte[] body = new HttpHelper(client).executeHttpGetRequest("http://127.0.0.1/private");
        Assertions.assertEquals(30 * 1024 * 1024, body.length);
        Assertions.assertEquals(6, calls.get());
    }

    @Test
    @DisplayName("Test analysis requires restricted source access")
    void testAnalysisRequiresRestrictedSourceAccess() {
        CloseableHttpClient client = mock(CloseableHttpClient.class);
        try (AnalysisBudget budget = new AnalysisBudget(120000)) {
            Assertions.assertThrows(
                    IOException.class, () -> new HttpHelper(client).executeHttpGetRequest(SOURCE));
        }
        verifyNoInteractions(client);
    }

    private BasicClassicHttpResponse response(int status, byte[] bytes) {
        BasicClassicHttpResponse r = new BasicClassicHttpResponse(status);
        r.setEntity(new ByteArrayEntity(bytes, ContentType.APPLICATION_OCTET_STREAM));
        return r;
    }

    @SuppressWarnings("unchecked")
    private void answer(
            CloseableHttpClient client, Function<ClassicHttpRequest, ClassicHttpResponse> responses)
            throws IOException {
        doAnswer(call -> ((HttpClientResponseHandler<Object>) call.getArgument(1))
                        .handleResponse(responses.apply(call.getArgument(0))))
                .when(client)
                .execute(any(ClassicHttpRequest.class), any(HttpClientResponseHandler.class));
    }

    @Test
    @DisplayName("Test rejects non HTTP before transport")
    void testRejectsNonHttpBeforeTransport() {
        CloseableHttpClient client = mock(CloseableHttpClient.class);
        Assertions.assertThrows(
                IOException.class, () -> new HttpHelper(client).executeHttpGetRequest("file:///etc/passwd"));
        verifyNoInteractions(client);
    }

    @Test
    @DisplayName("Test rejects private host before transport")
    void testRejectsPrivateHostBeforeTransport() {
        CloseableHttpClient client = mock(CloseableHttpClient.class);
        Assertions.assertThrows(IOException.class, () -> new HttpHelper(client, policy())
                .executeHttpGetRequest("http://127.0.0.1/private"));
        verifyNoInteractions(client);
    }

    @Test
    @DisplayName("Test rejects credentials and unlisted hosts")
    void testRejectsCredentialsAndUnlistedHosts() {
        HttpSourcePolicy p = policy();
        Assertions.assertThrows(IOException.class, () -> p.validate(URI.create("http://user:password@93.184.216.34/")));
        Assertions.assertThrows(IOException.class, () -> p.validate(URI.create("http://8.8.8.8/")));
    }

    @Test
    @DisplayName("Test explicit local exception is required")
    void testExplicitLocalExceptionIsRequired() throws Exception {
        HttpSourcePolicy p = policy();
        p.setAllowPrivateHosts(List.of("127.0.0.1"));
        p.validate(URI.create("http://127.0.0.1/test"));
    }

    @Test
    @DisplayName("Test preserves bytes and drops credentials")
    void testPreservesBytesAndDropsCredentials() throws Exception {
        CloseableHttpClient client = mock(CloseableHttpClient.class);
        answer(client, request -> {
            Assertions.assertNull(request.getFirstHeader("Authorization"));
            Assertions.assertNull(request.getFirstHeader("Cookie"));
            Assertions.assertNull(request.getFirstHeader("Proxy-Authorization"));
            return response(200, new byte[] {1, 2});
        });
        HttpGet request = new HttpGet(SOURCE);
        request.setHeader("Authorization", "Bearer test");
        request.setHeader("Cookie", "test");
        request.setHeader("Proxy-Authorization", "test");
        Assertions.assertArrayEquals(
                new byte[] {1, 2}, new HttpHelper(client, policy()).executeHttpGetRequest(request));
    }

    @Test
    @DisplayName("Test revalidates redirect targets")
    void testRevalidatesRedirectTargets() throws Exception {
        CloseableHttpClient client = mock(CloseableHttpClient.class);
        AtomicInteger calls = new AtomicInteger();
        answer(client, request -> {
            calls.incrementAndGet();
            BasicClassicHttpResponse r = response(302, new byte[0]);
            r.setHeader("Location", "http://127.0.0.1/private");
            return r;
        });
        Assertions.assertThrows(
                IOException.class, () -> new HttpHelper(client, policy()).executeHttpGetRequest(SOURCE));
        Assertions.assertEquals(1, calls.get());
    }

    @Test
    @DisplayName("Test bounds redirects")
    void testBoundsRedirects() throws Exception {
        CloseableHttpClient client = mock(CloseableHttpClient.class);
        AtomicInteger calls = new AtomicInteger();
        HttpSourcePolicy p = policy();
        p.setMaxRedirects(1);
        answer(client, request -> {
            calls.incrementAndGet();
            BasicClassicHttpResponse r = response(302, new byte[0]);
            r.setHeader("Location", "/again");
            return r;
        });
        Assertions.assertThrows(IOException.class, () -> new HttpHelper(client, p).executeHttpGetRequest(SOURCE));
        Assertions.assertEquals(2, calls.get());
    }

    @Test
    @DisplayName("Test shares byte budget across redirects")
    void testSharesByteBudgetAcrossRedirects() throws Exception {
        CloseableHttpClient client = mock(CloseableHttpClient.class);
        AtomicInteger calls = new AtomicInteger();
        HttpSourcePolicy p = policy();
        p.setMaxBytes(3);
        answer(client, request -> {
            BasicClassicHttpResponse r = response(calls.incrementAndGet() == 1 ? 302 : 200, new byte[] {1, 2});
            if (calls.get() == 1) {
                r.setHeader("Location", "/final");
            }
            return r;
        });
        Assertions.assertThrows(IOException.class, () -> new HttpHelper(client, p).executeHttpGetRequest(SOURCE));
        Assertions.assertEquals(2, calls.get());
    }

    @Test
    @DisplayName("Test bounds unknown length body")
    void testBoundsUnknownLengthBody() throws Exception {
        CloseableHttpClient client = mock(CloseableHttpClient.class);
        HttpSourcePolicy p = policy();
        p.setMaxBytes(2);
        answer(client, request -> {
            BasicClassicHttpResponse r = new BasicClassicHttpResponse(200);
            r.setEntity(new InputStreamEntity(
                    new ByteArrayInputStream(new byte[] {1, 2, 3}), -1, ContentType.APPLICATION_OCTET_STREAM));
            return r;
        });
        Assertions.assertThrows(IOException.class, () -> new HttpHelper(client, p).executeHttpGetRequest(SOURCE));
    }

    @Test
    @DisplayName("Test shares budget across pages")
    void testSharesBudgetAcrossPages() throws Exception {
        CloseableHttpClient client = mock(CloseableHttpClient.class);
        HttpSourcePolicy p = policy();
        p.setMaxBytes(3);
        answer(client, request -> response(200, new byte[] {1, 2}));
        HttpHelper h = new HttpHelper(client, p);
        HttpSourcePolicy.RequestBudget budget = p.newBudget();
        budget.nextPage();
        h.executeHttpGetRequest(new HttpGet(SOURCE), budget);
        budget.nextPage();
        Assertions.assertThrows(IOException.class, () -> h.executeHttpGetRequest(new HttpGet(SOURCE), budget));
    }

    @Test
    @DisplayName("Test analysis honours operator limit for unknown length HTTP body")
    void testAnalysisHonoursOperatorLimitForUnknownLengthHttpBody() throws Exception {
        try (AnalysisBudget analysis = new AnalysisBudget(120000)) {
            testBoundsUnknownLengthBody();
        }
    }

    @Test
    @DisplayName("Test analysis honours operator limit across pages")
    void testAnalysisHonoursOperatorLimitAcrossPages() throws Exception {
        try (AnalysisBudget analysis = new AnalysisBudget(120000)) {
            testSharesBudgetAcrossPages();
        }
    }

    @Test
    @DisplayName("Test smaller analysis limit stops unknown length stream at first excess byte")
    void testSmallerAnalysisLimitStopsUnknownLengthStreamAtFirstExcessByte() throws Exception {
        CloseableHttpClient client = mock(CloseableHttpClient.class);
        ByteArrayInputStream input = new ByteArrayInputStream(new byte[100]);
        answer(client, request -> {
            BasicClassicHttpResponse response = new BasicClassicHttpResponse(200);
            response.setEntity(new InputStreamEntity(input, -1, ContentType.APPLICATION_OCTET_STREAM));
            return response;
        });
        try (AnalysisBudget analysis = new AnalysisBudget(120000, 4)) {
            ResponseStatusException error = Assertions.assertThrows(
                    ResponseStatusException.class,
                    () -> new HttpHelper(client, policy()).executeHttpGetRequest(SOURCE));
            Assertions.assertEquals(413, error.getStatusCode().value());
            Assertions.assertEquals(95, input.available());
        }
    }

    @Test
    @DisplayName("Test existing HTTP import uses configured host outside analysis")
    void testExistingHttpImportUsesConfiguredHostOutsideAnalysis() throws Exception {
        CloseableHttpClient client = mock(CloseableHttpClient.class);
        answer(client, request -> response(200, new byte[] {1, 2}));
        HttpRetriever retriever = new HttpRetriever();
        ReflectionTestUtils.setField(
                retriever, "httpHelper", new HttpHelper(client, policy()));
        DataSourceDefinitionType source = new DataSourceDefinitionType()
                .type(DataSourceDefinitionType.TypeEnum.HTTP)
                .parameters(List.of(new ParameterValueType("URL", SOURCE)));
        try (InputStream stream = retriever.retrieveDataset(source).getData()) {
            Assertions.assertArrayEquals(new byte[] {1, 2}, stream.readAllBytes());
        }
    }

    @Test
    @DisplayName("Test OGC retriever shares configured limit across actual next link")
    void testOgcRetrieverSharesConfiguredLimitAcrossActualNextLink() throws Exception {
        byte[] first =
                "{\"type\":\"FeatureCollection\",\"features\":[],\"links\":[{\"rel\":\"next\",\"type\":\"application/geo+json\",\"href\":\"/next\"}]}"
                        .getBytes();
        byte[] last = "{\"type\":\"FeatureCollection\",\"features\":[],\"links\":[]}".getBytes();
        CloseableHttpClient client = mock(CloseableHttpClient.class);
        AtomicInteger pages = new AtomicInteger();
        answer(client, request -> {
            pages.incrementAndGet();
            return response(200, request.getPath().equals("/next") ? last : first);
        });
        HttpSourcePolicy policy = policy();
        APIFeaturesRetriever retriever =
                new APIFeaturesRetriever(new HttpHelper(client, policy));
        ReflectionTestUtils.setField(retriever, "sourcePolicy", policy);
        DataSourceDefinitionType source = new DataSourceDefinitionType()
                .type(DataSourceDefinitionType.TypeEnum.OGCAPI_FEATURES)
                .parameters(List.of(
                        new ParameterValueType("url", SOURCE),
                        new ParameterValueType("bboxType", "literal"),
                        new ParameterValueType("bbox", "6,50,8,52")));
        policy.setMaxBytes(first.length + last.length);
        Assertions.assertNotNull(retriever.retrieveDataset(source).getData());
        policy.setMaxBytes(first.length + last.length - 1);
        try (AnalysisBudget analysis = new AnalysisBudget(120000)) {
            Assertions.assertThrows(
                    WebSourceFetchException.class,
                    () -> retriever.retrieveDataset(source));
        }
        Assertions.assertEquals(4, pages.get());
    }

    @Test
    @DisplayName("Test rejects expired deadline before transport")
    void testRejectsExpiredDeadlineBeforeTransport() {
        CloseableHttpClient client = mock(CloseableHttpClient.class);
        Assertions.assertThrows(IOException.class, () -> new HttpHelper(client, policy())
                .executeHttpGetRequest(new HttpGet(SOURCE), new HttpSourcePolicy.RequestBudget(20, 0, 10)));
        verifyNoInteractions(client);
    }
}
