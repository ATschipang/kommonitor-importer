package org.n52.kommonitor.importer.io.http;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.DefaultSchemePortResolver;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.impl.routing.DefaultRoutePlanner;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.HttpClientResponseHandler;
import org.apache.hc.core5.util.Timeout;
import org.n52.kommonitor.importer.analysis.AnalysisBudget;
import org.n52.kommonitor.importer.io.http.HttpSourcePolicy.RequestBudget;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Helper class for executing HTTP requests
 * <p>
 * Bounded source HTTP transport. Source credentials are never forwarded.
 *
 * @author <a href="mailto:s.drost@52north.org">Sebastian Drost</a>
 */
public class HttpHelper implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(HttpHelper.class);
    private static final ScheduledExecutorService DEADLINES = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "source-http-deadline");
        thread.setDaemon(true);
        return thread;
    });
    private final CloseableHttpClient client;
    private final HttpSourcePolicy policy;

    public static HttpClientBuilder getHttpClientBuilder(HttpSourcePolicy policy) {
        PoolingHttpClientConnectionManagerBuilder connections =
                PoolingHttpClientConnectionManagerBuilder.create().setDnsResolver(policy);
        if (policy.isRestricted()) {
            connections.setDefaultConnectionConfig(ConnectionConfig.custom()
                    .setConnectTimeout(Timeout.ofSeconds(5))
                    .setSocketTimeout(Timeout.ofSeconds(policy.getTimeoutSeconds()))
                    .build());
        }
        return HttpClients.custom()
                .disableRedirectHandling()
                .disableAutomaticRetries()
                .setRoutePlanner(new DefaultRoutePlanner(
                        DefaultSchemePortResolver.INSTANCE))
                .setConnectionManager(connections.build());
    }

    public static HttpHelper getBasicHttpHelper() throws IOException {
        HttpSourcePolicy policy = new HttpSourcePolicy();
        return new HttpHelper(getHttpClientBuilder(policy).build(), policy);
    }

    public HttpHelper(CloseableHttpClient client) {
        this(client, new HttpSourcePolicy());
    }

    public HttpHelper(CloseableHttpClient client, HttpSourcePolicy policy) {
        this.client = client;
        this.policy = policy;
    }

    public byte[] executeHttpGetRequest(String url) throws IOException {
        try {
            return executeHttpGetRequest(new HttpGet(URI.create(url)));
        } catch (IllegalArgumentException ex) {
            throw new IOException("Invalid source URL.", ex);
        }
    }

    public byte[] executeHttpGetRequest(HttpGet request) throws IOException {
        RequestBudget budget = policy.newBudget();
        budget.nextPage();
        return executeHttpGetRequest(request, budget);
    }

    public byte[] executeHttpGetRequest(HttpGet initial, RequestBudget budget) throws IOException {
        URI target;
        try {
            target = initial.getUri();
        } catch (URISyntaxException ex) {
            throw new IOException("Invalid source URL.", ex);
        }
        for (int redirects = 0; ; redirects++) {
            policy.validate(target);
            HttpGet request = new HttpGet(target);
            request.setHeader(
                    "Accept",
                    initial.getFirstHeader("Accept") != null
                            ? initial.getFirstHeader("Accept").getValue()
                            : "*/*");
            RequestConfig.Builder config = RequestConfig.custom().setRedirectsEnabled(false);
            ScheduledFuture<?> cancellation = null;
            if (budget.hasDeadline()) {
                config.setConnectionRequestTimeout(Timeout.ofMilliseconds(budget.remainingMillis()))
                        .setResponseTimeout(Timeout.ofMilliseconds(budget.remainingMillis()));
                cancellation = DEADLINES.schedule(request::cancel, budget.remainingMillis(), TimeUnit.MILLISECONDS);
            }
            request.setConfig(config.build());
            Response result;
            try {
                result = client.execute(request, response -> {
                    try {
                        return readResponse(response, budget);
                    } catch (IOException | RuntimeException failure) {
                        // Cancel before the client closes (and potentially drains) a streaming entity.
                        request.cancel();
                        throw failure;
                    }
                });
            } catch (IOException ex) {
                request.cancel();
                throw ex;
            } finally {
                if (cancellation != null) {
                    cancellation.cancel(false);
                }
            }
            if (result.location() == null) {
                return result.bytes();
            }
            if (AnalysisBudget.active() || redirects >= policy.redirectLimit()) {
                throw new IOException("Source redirect limit exceeded.");
            }
            try {
                target = target.resolve(result.location());
            } catch (IllegalArgumentException ex) {
                throw new IOException("Invalid source redirect.", ex);
            }
        }
    }

    private Response readResponse(ClassicHttpResponse response, RequestBudget budget) throws IOException {
        int status = response.getCode();
        if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
            Header location = response.getFirstHeader("Location");
            if (location == null) {
                throw new IOException("Source redirect has no location.");
            }
            readBody(response.getEntity(), budget);
            return new Response(null, location.getValue());
        }
        if (status < 200 || status >= 300) {
            throw new IOException("Source returned HTTP status " + status + ".");
        }
        HttpEntity entity = response.getEntity();
        if (entity == null) {
            throw new IOException("Source response contains no content.");
        }
        return new Response(readBody(entity, budget), null);
    }

    private byte[] readBody(HttpEntity entity, RequestBudget budget) throws IOException {
        if (entity == null) {
            return new byte[0];
        }
        budget.checkLength(entity.getContentLength());
        InputStream input = entity.getContent(); // closed by the response handler
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer, 0, 1 + (int) Math.min(buffer.length - 1, budget.remainingBytes()))) != -1) {
            budget.consume(count);
            output.write(buffer, 0, count);
        }
        budget.remainingMillis();
        return output.toByteArray();
    }

    private record Response(byte[] bytes, String location) {}

    public String executeHttpGetRequestAsString(HttpGet request) throws IOException {
        return new String(executeHttpGetRequest(request), StandardCharsets.UTF_8);
    }

    public String executeHttpGetRequestAsString(String url) throws IOException {
        return new String(executeHttpGetRequest(url), StandardCharsets.UTF_8);
    }

    @Override
    public void close() {
        try {
            client.close();
        } catch (IOException ex) {
            LOG.error("Closing source HTTP client failed.", ex);
        }
    }
}
