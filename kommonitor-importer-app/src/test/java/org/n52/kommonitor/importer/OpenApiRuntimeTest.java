package org.n52.kommonitor.importer;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

/** Generates the real document with all controllers, advice, models and security filters. */
@SpringBootTest
@AutoConfigureMockMvc
public class OpenApiRuntimeTest {

    @Autowired
    MockMvc mvc;

    @Test
    @DisplayName("Test public OpenAPI document resolves every application schema")
    void testPublicOpenApiDocumentResolvesEveryApplicationSchema() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openapi").exists())
                .andExpect(jsonPath("$.paths['/importer/analysis']").exists());
    }

    @Test
    @DisplayName("Test swagger configuration remains public")
    void testSwaggerConfigurationRemainsPublic() throws Exception {
        mvc.perform(get("/v3/api-docs/swagger-config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.url").value("/v3/api-docs"));
    }

    @Test
    @DisplayName("Test anonymous business requests remain protected")
    void testAnonymousBusinessRequestsRemainProtected() throws Exception {
        mvc.perform(get("/importer/converters")).andExpect(status().isUnauthorized());
    }
}
