package org.n52.kommonitor.importer;

import java.io.IOException;
import java.net.Authenticator;
import java.net.InetSocketAddress;
import java.net.PasswordAuthentication;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.hc.client5.http.auth.AuthScope;
import org.apache.hc.client5.http.auth.UsernamePasswordCredentials;
import org.apache.hc.client5.http.impl.DefaultHttpRequestRetryStrategy;
import org.apache.hc.client5.http.impl.auth.BasicCredentialsProvider;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.routing.SystemDefaultRoutePlanner;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.core5.http.HttpRequest;
import org.apache.hc.core5.http.HttpResponse;
import org.apache.hc.core5.http.Method;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.n52.kommonitor.importer.io.http.HttpHelper;
import org.n52.kommonitor.importer.io.http.HttpSourcePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.restclient.RestTemplateBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.client.DefaultResponseErrorHandler;
import org.springframework.web.client.RestTemplate;

import jakarta.annotation.PostConstruct;

@Configuration
@Order(Ordered.HIGHEST_PRECEDENCE)
public class GlobalProxyConfig {

    private static final Logger log = LoggerFactory.getLogger(GlobalProxyConfig.class);

    private static final DefaultHttpRequestRetryStrategy READ_RETRIES = new DefaultHttpRequestRetryStrategy() {
        @Override
        protected boolean handleAsIdempotent(HttpRequest request) {
            return Method.GET.isSame(request.getMethod())
                    || Method.HEAD.isSame(request.getMethod())
                    || Method.OPTIONS.isSame(request.getMethod())
                    || Method.TRACE.isSame(request.getMethod());
        }

        @Override
        public boolean retryRequest(HttpResponse response, int execCount, HttpContext context) {
            // Apache's response retry also applies to buffered POST bodies unless the request is checked.
            HttpRequest request = HttpClientContext.adapt(context).getRequest();
            return request != null && handleAsIdempotent(request) && super.retryRequest(response, execCount, context);
        }
    };

    @Value("${proxy.host:#{null}}")
    private String proxyHost;

    @Value("${proxy.port:#{null}}")
    private Integer proxyPort;

    @Value("${proxy.user:#{null}}")
    private String proxyUser;

    @Value("${proxy.password:#{null}}")
    private String proxyPassword;

    @Value("${proxy.nonProxyHosts:#{null}}")
    private String proxyNonProxyHosts;

    @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri:#{null}}")
    private String jwkSetUri;
    
    @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri:#{null}}")
    private String issuerUri;
    
    @Value("${kommonitor.importer.datamanagement-api-url:}")
    private String dataManagementApiUrl;

    private Set<Pattern> nonProxyPatterns = Collections.emptySet();
    
    /**
     * Hilfsmethode zur Prüfung der Basis-Proxy-Konfiguration
     */
    private boolean isProxyConfigured() {
        return proxyHost != null && !proxyHost.trim().isEmpty() && proxyPort != null && proxyPort > 0;
    }
    
    /**
     * Hilfsmethode zur Prüfung, ob Proxy-Credentials vorhanden sind
     */
    private boolean hasProxyCredentials() {
        return proxyUser != null && !proxyUser.trim().isEmpty();
    }
    
    /**
     * Validiert die Proxy-Parameter und gibt hilfreiche Warnungen in den Logs aus.
     */
    private void validateProxyConfig() {
        boolean hasHost = proxyHost != null && !proxyHost.trim().isEmpty();
        boolean hasPort = proxyPort != null && proxyPort > 0;
        boolean hasUser = proxyUser != null && !proxyUser.trim().isEmpty();
        boolean hasPass = proxyPassword != null && !proxyPassword.trim().isEmpty();

        // Fall 1: Host da, aber Port fehlt (oder umgekehrt)
        if (hasHost != hasPort) {
            log.warn("INCOMPLETE PROXY CONFIGURATION: Both 'proxy.host' and 'proxy.port' must be set. " +
                     "Current state: host={}, port={}. Proxy will be DISABLED.", proxyHost, proxyPort);
        }

        // Fall 2: User da, aber Passwort fehlt (oder umgekehrt)
        if (hasUser != hasPass) {
            log.warn("INCOMPLETE PROXY CREDENTIALS: Both 'proxy.user' and 'proxy.password' should be set for authenticated proxies. " +
                     "Current state: user={}, password={}. Proxy authentication might fail.", 
                     proxyUser, (hasPass ? "********" : "MISSING"));
        }
    }
    
    @PostConstruct
    public void init() {
    	
    	// 1. Prüfung auf Unvollständigkeit (Wichtig für Admins!)
        validateProxyConfig();
    	
        // Erst die Hosts mergen und System Properties setzen
        setupSystemProperties();
        // Dann sofort die Patterns daraus generieren
        setupNonProxyPatterns();
    }
    
    private void setupSystemProperties() {
        if (isProxyConfigured()) {
            log.info("Initializing global JVM proxy settings: {}:{}", proxyHost, proxyPort);
            
            String existingHosts = System.getProperty("http.nonProxyHosts");
            Set<String> hosts = new HashSet<>(Arrays.asList(
                "localhost", "127.0.0.1"
            ));

            if (existingHosts != null && !existingHosts.isEmpty()) {
                Arrays.stream(existingHosts.split("\\|"))
                      .map(String::trim)
                      .filter(s -> !s.isEmpty())
                      .forEach(hosts::add);
            }

            if (proxyNonProxyHosts != null && !proxyNonProxyHosts.trim().isEmpty()) {
                Arrays.stream(proxyNonProxyHosts.split("[,|]"))
                      .map(String::trim)
                      .filter(s -> !s.isEmpty())
                      .forEach(hosts::add);
            }

            String combinedHosts = String.join("|", hosts);
            System.setProperty("http.nonProxyHosts", combinedHosts);
            System.setProperty("https.nonProxyHosts", combinedHosts);
        	
            System.setProperty("jdk.http.auth.tunneling.disabledSchemes", "");
            System.setProperty("http.proxyHost", proxyHost);
            System.setProperty("http.proxyPort", String.valueOf(proxyPort));
            System.setProperty("https.proxyHost", proxyHost);
            System.setProperty("https.proxyPort", String.valueOf(proxyPort));
            
            if (hasProxyCredentials()) {
                Authenticator.setDefault(new Authenticator() {
                    @Override
                    protected PasswordAuthentication getPasswordAuthentication() {
                        // Explizite Prüfung: Nur für Proxies!
                        if (getRequestorType() == RequestorType.PROXY
                                && proxyHost.equalsIgnoreCase(getRequestingHost())
                                && proxyPort == getRequestingPort()) {
                            return new PasswordAuthentication(proxyUser, proxyPassword.toCharArray());
                        }
                        return null; 
                    }
                });
            }
        }
    }

    private void setupNonProxyPatterns() {
    	if (isProxyConfigured()) {
    		String systemNonProxy = System.getProperty("http.nonProxyHosts", "");
            this.nonProxyPatterns = Arrays.stream(systemNonProxy.split("\\|"))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .map(host -> host.replace(".", "\\.").replace("*", ".*"))
                    .map(regex -> Pattern.compile("^" + regex + "$", Pattern.CASE_INSENSITIVE))
                    .collect(Collectors.toSet());
                    
            log.info("Initialized Proxy Bypass for hosts: {}", systemNonProxy);
    	}
        
    }
    
    private boolean isInternal(String host) {
        if (host == null || host.isEmpty()) return false;
        return nonProxyPatterns.stream().anyMatch(pattern -> pattern.matcher(host).matches());
    }

    private ProxySelector buildProxySelector() {
        return new ProxySelector() {
            @Override
            public List<Proxy> select(URI uri) {
                if (isInternal(uri.getHost())) {
                    log.debug("Internal request to {} - bypassing proxy.", uri.getHost());
                    return List.of(Proxy.NO_PROXY);
                }
                return List.of(new Proxy(Proxy.Type.HTTP, new InetSocketAddress(proxyHost, proxyPort)));
            }

            @Override
            public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
                log.error("Connection to proxy {}:{} failed for URI: {}", proxyHost, proxyPort, uri, ioe);
            }
        };
    }

    /**
     * Applies proxy settings (route planner + credentials) to an Apache HttpClient 5 builder.
     * Uses the JVM system properties set during initialization for routing decisions, so that
     * nonProxyHosts are respected automatically.
     */
    public void applyProxyToApacheBuilder(HttpClientBuilder builder) {
        builder.disableRedirectHandling();
        builder.setRetryStrategy(READ_RETRIES);
        builder.setRoutePlanner(new SystemDefaultRoutePlanner(null, ProxySelector.getDefault()));
        if (isProxyConfigured() && hasProxyCredentials()) {
            BasicCredentialsProvider creds = new BasicCredentialsProvider();
            creds.setCredentials(
                new AuthScope(proxyHost, proxyPort),
                new UsernamePasswordCredentials(proxyUser, proxyPassword.toCharArray())
            );
            builder.setDefaultCredentialsProvider(creds);
        }
    }

    @Bean
    public HttpHelper httpHelper(HttpSourcePolicy policy) throws IOException {
        HttpClientBuilder builder = HttpHelper.getHttpClientBuilder(policy);
        if (policy.isRestricted()) {
            // Source DNS validation must resolve the address used by the actual connection.
            // A remote proxy could resolve a different private address, so restricted sources use direct routes.
            log.info("HttpHelper: restricted sources use direct routes.");
        } else {
            applyProxyToApacheBuilder(builder);
            log.info("HttpHelper: {} proxy for Apache HttpClient.",
                    isProxyConfigured() ? "Configured " + proxyHost + ":" + proxyPort + " as" : "No");
        }
        return new HttpHelper(builder.build(), policy);
    }

    private boolean acceptsBearer(URI target) {
        if (dataManagementApiUrl == null || dataManagementApiUrl.isBlank() || target.getRawUserInfo() != null) {
            return false;
        }
        try {
            URI base = URI.create(dataManagementApiUrl);
            int targetPort = target.getPort() >= 0
                    ? target.getPort()
                    : ("https".equalsIgnoreCase(target.getScheme()) ? 443 : 80);
            int basePort = base.getPort() >= 0
                    ? base.getPort()
                    : ("https".equalsIgnoreCase(base.getScheme()) ? 443 : 80);
            if (base.getHost() == null
                    || !base.getHost().equalsIgnoreCase(target.getHost())
                    || !base.getScheme().equalsIgnoreCase(target.getScheme())
                    || targetPort != basePort) {
                return false;
            }
            String path = new URI(null, null, target.getPath(), null).normalize().getPath();
            String prefix = new URI(null, null, base.getPath(), null)
                    .normalize()
                    .getPath()
                    .replaceAll("/+$", "");
            return path.equals(prefix) || path.startsWith(prefix + "/");
        } catch (IllegalArgumentException | URISyntaxException ex) {
            return false;
        }
    }

    @Bean
    @Primary
    public RestTemplate restTemplate(RestTemplateBuilder builder) {
        HttpClientBuilder httpClientBuilder = HttpClientBuilder.create();
        applyProxyToApacheBuilder(httpClientBuilder);

        if (isProxyConfigured()) {
            log.info("RestTemplate: Proxy configuration detected ({}:{}).", proxyHost, proxyPort);
        } else {
            log.info("RestTemplate: No proxy configured (direct connection).");
        }

        HttpComponentsClientHttpRequestFactory requestFactory = new HttpComponentsClientHttpRequestFactory(httpClientBuilder.build());
        requestFactory.setConnectionRequestTimeout(Duration.ofSeconds(10));

        return builder
                .requestFactory(() -> requestFactory)
                .additionalInterceptors((request, body, execution) -> {
                    String host = request.getURI().getHost();

                    // Propagate the caller token only to the configured management API.
                    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
                    if (auth instanceof JwtAuthenticationToken jwt && acceptsBearer(request.getURI())) {
                        request.getHeaders().setBearerAuth(jwt.getToken().getTokenValue());
                        log.debug("Propagated Bearer Token to host: {}", host);
                    }

                    return execution.execute(request, body);
                })
                .build();
    }
    
    @Bean
    public JwtDecoder jwtDecoder() {
    	NimbusJwtDecoder jwtDecoder = null;
		
    	// 1. Basis-Decoder mit der JWK-Set-URI erstellen
        if (isProxyConfigured()) {
            log.info("Configuring JwtDecoder to use Proxy {}:{}", proxyHost, proxyPort);

            HttpClientBuilder httpClientBuilder = HttpClientBuilder.create();
            applyProxyToApacheBuilder(httpClientBuilder);

            HttpComponentsClientHttpRequestFactory requestFactory = new HttpComponentsClientHttpRequestFactory(httpClientBuilder.build());
            RestTemplate restTemplate = new RestTemplate(requestFactory);
            
            // WICHTIG: Verbessertes Error Handling für den Zertifikats-Abruf
            restTemplate.setErrorHandler(new DefaultResponseErrorHandler() {
                public void handleError(java.io.IOException e) {
                    log.error("Failed to fetch JWKS from {} via Proxy. Check proxy credentials and connectivity.", jwkSetUri, e);
                }
            });

            jwtDecoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri)
                    .restOperations(restTemplate)
                    .build();
        }
        else {
        	log.info("No proxy configured for JwtDecoder. Using direct connection to {}", jwkSetUri);
            jwtDecoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build();
        }
        
     // 2. Optionale Validatoren vorbereiten
        OAuth2TokenValidator<Jwt> defaultValidator = JwtValidators.createDefault();

        if (issuerUri != null && !issuerUri.isEmpty()) {
            log.info("Adding optional Issuer validation for URI: {}", issuerUri);
            
            // Erstellt einen kombinierten Validator (Timestamp + Issuer)
            OAuth2TokenValidator<Jwt> issuerValidator = new JwtIssuerValidator(issuerUri);
            OAuth2TokenValidator<Jwt> combinedValidator = new DelegatingOAuth2TokenValidator<>(defaultValidator, issuerValidator);
            
            jwtDecoder.setJwtValidator(combinedValidator);
        } else {
            log.warn("No issuer-uri provided. JWT issuer validation is DISABLED!");
            jwtDecoder.setJwtValidator(defaultValidator);
        }
        
        return jwtDecoder; 
    }

    
}