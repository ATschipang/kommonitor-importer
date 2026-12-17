package org.n52.kommonitor.importer;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.sun.net.httpserver.HttpServer;

import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.restclient.RestTemplateBuilder;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

public class GlobalProxySecurityTest {

    @Test
    @DisplayName("Test management redirect does not forward caller token")
    void testManagementRedirectDoesNotForwardCallerToken() throws Exception {
        AtomicInteger redirectedRequests = new AtomicInteger();
        HttpServer target = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        HttpServer management =
                HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        target.createContext("/outside", exchange -> {
            redirectedRequests.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        management.createContext("/management", exchange -> {
            exchange.getResponseHeaders()
                    .add("Location", "http://127.0.0.1:" + target.getAddress().getPort() + "/outside");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        target.start();
        management.start();
        try {
            String url = "http://127.0.0.1:" + management.getAddress().getPort() + "/management";
            GlobalProxyConfig config = new GlobalProxyConfig();
            ReflectionTestUtils.setField(config, "dataManagementApiUrl", url);
            SecurityContextHolder.getContext()
                    .setAuthentication(new JwtAuthenticationToken(Jwt.withTokenValue("test-only")
                            .header("alg", "none")
                            .subject("tester")
                            .build()));
            ResponseEntity<String> result =
                    config.restTemplate(new RestTemplateBuilder()).getForEntity(url, String.class);
            Assertions.assertEquals(
                    302, result.getStatusCode().value());
            Assertions.assertEquals(0, redirectedRequests.get());
        } finally {
            SecurityContextHolder.clearContext();
            management.stop(0);
            target.stop(0);
        }
    }

    @Test
    @DisplayName("Test bearer only goes to configured management base")
    void testBearerOnlyGoesToConfiguredManagementBase() {
        GlobalProxyConfig config = new GlobalProxyConfig();
        ReflectionTestUtils.setField(config, "dataManagementApiUrl", "https://management.invalid/management");
        RestTemplate template = config.restTemplate(new RestTemplateBuilder());
        MockRestServiceServer server = MockRestServiceServer.bindTo(template).build();
        server.expect(requestTo("https://external.invalid/geocode"))
                .andExpect(headerDoesNotExist("Authorization"))
                .andRespond(withSuccess());
        server.expect(requestTo("https://management.invalid/management/public/resources"))
                .andExpect(header("Authorization", "Bearer test-only"))
                .andRespond(withSuccess());
        server.expect(requestTo("https://management.invalid/other"))
                .andExpect(headerDoesNotExist("Authorization"))
                .andRespond(withSuccess());
        server.expect(requestTo("https://management.invalid:444/management/resources"))
                .andExpect(headerDoesNotExist("Authorization"))
                .andRespond(withSuccess());
        SecurityContextHolder.getContext()
                .setAuthentication(new JwtAuthenticationToken(Jwt.withTokenValue("test-only")
                        .header("alg", "none")
                        .subject("tester")
                        .build()));
        try {
            template.getForObject("https://external.invalid/geocode", String.class);
            template.getForObject("https://management.invalid/management/public/resources", String.class);
            template.getForObject("https://management.invalid/other", String.class);
            template.getForObject("https://management.invalid:444/management/resources", String.class);
            server.verify();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
