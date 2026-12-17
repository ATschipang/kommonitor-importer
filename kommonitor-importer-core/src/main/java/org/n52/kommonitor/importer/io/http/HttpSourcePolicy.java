package org.n52.kommonitor.importer.io.http;

import jakarta.annotation.PostConstruct;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.apache.hc.client5.http.DnsResolver;
import org.n52.kommonitor.importer.analysis.AnalysisBudget;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * One policy for source requests, redirects, paging and the connection manager's DNS lookup.
 * <p>
 * Restrictions apply only if {@code restricted} is enabled or an analysis is running. Otherwise source
 * requests keep the unrestricted behavior of earlier releases.
 */
@Component
@ConfigurationProperties("kommonitor.importer.sources")
public class HttpSourcePolicy implements DnsResolver {

    private static final ExecutorService DNS =
            new ThreadPoolExecutor(0, 4, 30, TimeUnit.SECONDS, new SynchronousQueue<>(), task -> {
                Thread thread = new Thread(task, "source-dns");
                thread.setDaemon(true);
                return thread;
            });
    private static final int UNRESTRICTED_MAX_REDIRECTS = 50;
    private boolean restricted;
    private List<String> allowedHosts = new ArrayList<>();
    private List<String> allowPrivateHosts = new ArrayList<>();
    private long maxBytes = 20L * 1024 * 1024;
    private long timeoutSeconds = 30;
    private int maxPages = 10;
    private int maxRedirects = 3;

    public boolean isRestricted() {
        return restricted;
    }

    public void setRestricted(boolean value) {
        restricted = value;
    }

    public List<String> getAllowedHosts() {
        return allowedHosts;
    }

    public void setAllowedHosts(List<String> value) {
        allowedHosts = value;
    }

    public List<String> getAllowPrivateHosts() {
        return allowPrivateHosts;
    }

    public void setAllowPrivateHosts(List<String> value) {
        allowPrivateHosts = value;
    }

    public long getMaxBytes() {
        return maxBytes;
    }

    public void setMaxBytes(long value) {
        if (value <= 0 || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid source byte limit.");
        }
        maxBytes = value;
    }

    public long getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public void setTimeoutSeconds(long value) {
        if (value <= 0 || value > 3600) {
            throw new IllegalArgumentException("Invalid source timeout.");
        }
        timeoutSeconds = value;
    }

    public int getMaxPages() {
        return maxPages;
    }

    public void setMaxPages(int value) {
        if (value <= 0) {
            throw new IllegalArgumentException("Invalid source page limit.");
        }
        maxPages = value;
    }

    public int getMaxRedirects() {
        return maxRedirects;
    }

    public void setMaxRedirects(int value) {
        if (value < 0) {
            throw new IllegalArgumentException("Invalid source redirect limit.");
        }
        maxRedirects = value;
    }

    /** Returns the redirect limit that applies to the current request. */
    public int redirectLimit() {
        return limited() ? maxRedirects : UNRESTRICTED_MAX_REDIRECTS;
    }

    private boolean limited() {
        return restricted || AnalysisBudget.active();
    }

    @PostConstruct
    void warnIfNoHostsAllowed() {
        if (restricted && allowedHosts.stream().allMatch(String::isBlank)) {
            LoggerFactory.getLogger(HttpSourcePolicy.class)
                    .warn(
                            "kommonitor.importer.sources.allowed-hosts is empty. HTTP and OGC API Features sources "
                                    + "are disabled, including existing import definitions. Configure the required source hosts.");
        }
    }

    public void validate(URI target) throws IOException {
        if (!restricted) {
            if (AnalysisBudget.active()) {
                throw new IOException("Analysis of web sources requires restricted source access.");
            }
            if (target == null || target.getHost() == null) {
                throw new IOException("Invalid source URL.");
            }
            return;
        }
        if (target == null
                || !("http".equalsIgnoreCase(target.getScheme()) || "https".equalsIgnoreCase(target.getScheme()))
                || target.getRawUserInfo() != null
                || target.getHost() == null
                || target.getFragment() != null) {
            throw new IOException("Only configured HTTP(S) source targets without credentials are allowed.");
        }
        resolve(target.getHost());
    }

    private boolean contains(List<String> values, String host) {
        return values.stream().anyMatch(value -> value.trim().equalsIgnoreCase(host));
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        if (!restricted) {
            return InetAddress.getAllByName(host);
        }
        if (!contains(allowedHosts, host)) {
            throw new UnknownHostException("Source host is not allowed.");
        }
        InetAddress[] addresses;
        Future<InetAddress[]> lookup;
        try {
            lookup = DNS.submit(() -> InetAddress.getAllByName(host));
        } catch (RejectedExecutionException ex) {
            throw new UnknownHostException("Source DNS lookup capacity exceeded.");
        }
        try {
            addresses = lookup.get(Math.min(5, timeoutSeconds), TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            lookup.cancel(true);
            throw new UnknownHostException("Source DNS lookup interrupted.");
        } catch (ExecutionException | TimeoutException ex) {
            lookup.cancel(true);
            throw new UnknownHostException("Source DNS lookup failed or timed out.");
        }
        if (!contains(allowPrivateHosts, host)) {
            for (InetAddress address : addresses) {
                if (!isPublicAddress(address)) {
                    throw new UnknownHostException("Source resolves to a prohibited address.");
                }
            }
        }
        return addresses;
    }

    @Override
    public String resolveCanonicalHostname(String host) throws UnknownHostException {
        resolve(host);
        return host;
    }

    static boolean isPublicAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        int first = bytes[0] & 255;
        if (bytes.length == 16) {
            return (first & 0xe0) == 0x20;
        }
        int second = bytes[1] & 255;
        return first != 0
                && first != 10
                && first != 127
                && first < 224
                && !(first == 100 && second >= 64 && second <= 127)
                && !(first == 169 && second == 254)
                && !(first == 172 && second >= 16 && second <= 31)
                && !(first == 192 && (second == 168 || second == 0))
                && !(first == 198 && (second == 18 || second == 19));
    }

    public RequestBudget newBudget() {
        if (limited()) {
            return new RequestBudget(maxBytes, timeoutSeconds, maxPages);
        }
        return RequestBudget.unlimited();
    }

    /** A retrieval shares one byte/deadline/page budget across all of its HTTP pages and redirects. */
    public static final class RequestBudget {

        private static final long MAX_ARRAY_BYTES = Integer.MAX_VALUE - 8;
        private long remainingBytes;
        private final boolean limitedByAnalysis;
        private final boolean hasDeadline;
        private final long deadline;
        private final int maxPages;
        private int pages;

        public RequestBudget(long maxBytes, long timeoutSeconds, int maxPages) {
            this(maxBytes, true, timeoutSeconds, maxPages);
        }

        private RequestBudget(long maxBytes, boolean hasDeadline, long timeoutSeconds, int maxPages) {
            long analysisLimit = AnalysisBudget.maxSourceBytes();
            this.limitedByAnalysis = analysisLimit < maxBytes;
            this.remainingBytes = Math.min(maxBytes, analysisLimit);
            this.hasDeadline = hasDeadline;
            this.deadline = hasDeadline ? System.nanoTime() + timeoutSeconds * 1_000_000_000L : 0;
            this.maxPages = maxPages;
        }

        /** Budget without time and page limits; only the size of one in-memory response is bounded. */
        static RequestBudget unlimited() {
            return new RequestBudget(MAX_ARRAY_BYTES, false, 0, Integer.MAX_VALUE);
        }

        public boolean hasDeadline() {
            return hasDeadline;
        }

        public void nextPage() throws IOException {
            if (++pages > maxPages) {
                throw new IOException("Source page limit exceeded.");
            }
            remainingMillis();
        }

        public long remainingMillis() throws IOException {
            if (!hasDeadline) {
                return Long.MAX_VALUE;
            }
            long nanos = deadline - System.nanoTime();
            if (nanos <= 0) {
                throw new IOException("Source retrieval deadline exceeded.");
            }
            return Math.max(1L, nanos / 1_000_000L);
        }

        public void consume(int count) throws IOException {
            remainingMillis();
            checkLength(count);
            remainingBytes -= count;
        }

        void checkLength(long count) throws IOException {
            if (count > remainingBytes) {
                if (limitedByAnalysis) {
                    throw new ResponseStatusException(
                            HttpStatus.PAYLOAD_TOO_LARGE,
                            "The source exceeds the configured file size limit.");
                }
                throw new IOException("Source byte limit exceeded.");
            }
        }

        public long remainingBytes() {
            return remainingBytes;
        }
    }
}
