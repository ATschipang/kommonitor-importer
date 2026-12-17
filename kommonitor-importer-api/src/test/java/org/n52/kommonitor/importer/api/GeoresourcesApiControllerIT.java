package org.n52.kommonitor.importer.api;

import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import org.apache.hc.core5.http.ContentType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;
import org.n52.kommonitor.datamanagement.api.client.GeoresourcesApi;
import org.n52.kommonitor.importer.api.encoder.SpatialResourceJsonEncoder;
import org.n52.kommonitor.importer.api.handler.GeoresourceImportHandler;
import org.n52.kommonitor.importer.api.handler.GeoresourceUpdateHandler;
import org.n52.kommonitor.importer.api.handler.ApiExceptionHandler;
import org.n52.kommonitor.importer.api.handler.RequestHandlerRepository;
import org.n52.kommonitor.importer.converter.AbstractConverter;
import org.n52.kommonitor.importer.converter.ConverterRepository;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.entities.SpatialResource;
import org.n52.kommonitor.importer.exceptions.ConverterException;
import org.n52.kommonitor.importer.exceptions.DataSourceRetrieverException;
import org.n52.kommonitor.importer.exceptions.ImportParameterException;
import org.n52.kommonitor.importer.io.datasource.AbstractDataSourceRetriever;
import org.n52.kommonitor.importer.io.datasource.DataSourceRetrieverRepository;
import org.n52.kommonitor.importer.utils.EntityValidator;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Optional;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * @author @author <a href="mailto:s.drost@52north.org">Sebastian Drost</a>
 */
@ExtendWith(SpringExtension.class)
@WebMvcTest(GeoresourcesApiController.class)
@ContextConfiguration(classes = {GeoresourcesApiController.class, RequestHandlerRepository.class, GeoresourceImportHandler.class, GeoresourceUpdateHandler.class, ApiExceptionHandler.class, EntityValidator.class})
public class GeoresourcesApiControllerIT {

    private static final String RESOURCE_ID = "testID";
    private static final String BASE_PATH = "/importer";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ConverterRepository converterRepository;

    @MockitoBean
    private AbstractConverter converter;

    @MockitoBean
    private DataSourceRetrieverRepository retrieverRepository;

    @MockitoBean
    private AbstractDataSourceRetriever<?> retriever;

    @MockitoBean
    private SpatialResourceJsonEncoder encoder;

    @MockitoBean
    private GeoresourcesApi apiClient;

    @MockitoBean
    private EntityValidator validator;

    @MockitoBean
    private ImportMonitor monitor;

    private static ImportGeoresourcePOSTInputType geoImportBody;

    private static UpdateGeoresourcePOSTInputType geoUpdateBody;

    private static ObjectMapper mapper;

    @BeforeAll
    static void init() {
        geoImportBody = createGeoresourceImportType();
        geoUpdateBody = createGeoresourceUpdateType();

        mapper = JsonMapper.builder().build();
    }

    @Test
    @DisplayName("Test importGeoresource responds with 200 status code")
    public void testImportGeoresource() throws Exception {
        prepareMocks();
        Mockito.when(retrieverRepository.getDataSourceRetriever(Mockito.anyString())).thenReturn(Optional.of(retriever));
        Mockito.when(converterRepository.getConverter(Mockito.anyString())).thenReturn(Optional.of(converter));
        geoImportBody.setDryRun(false);

        this.mockMvc.perform(post(BASE_PATH + "/georesources")
                .contentType(ContentType.APPLICATION_JSON.getMimeType())
                .content(mapper.writeValueAsString(geoImportBody)))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.content().contentType(ContentType.APPLICATION_JSON.getMimeType()))
                .andExpect(jsonPath("$.uri").value(RESOURCE_ID));
    }

    @Test
    @DisplayName("Test importGeoresource dry run responds with 200 status code")
    public void testImportGeoresourceDryRun() throws Exception {
        prepareMocks();
        Mockito.when(retrieverRepository.getDataSourceRetriever(Mockito.anyString())).thenReturn(Optional.of(retriever));
        Mockito.when(converterRepository.getConverter(Mockito.anyString())).thenReturn(Optional.of(converter));
        geoImportBody.setDryRun(true);

        this.mockMvc.perform(post(BASE_PATH + "/georesources")
                .contentType(ContentType.APPLICATION_JSON.getMimeType())
                .content(mapper.writeValueAsString(geoImportBody)))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.content().contentType(ContentType.APPLICATION_JSON.getMimeType()))
                .andExpect(jsonPath("$.uri").isEmpty());
    }

    @Test
    @DisplayName("Test importGeoresource responds with 400 status code for non valid request content")
    public void testImportGeoresourceForNonValidRequestContent() throws Exception {
        prepareMocks();
        Mockito.when(retrieverRepository.getDataSourceRetriever(Mockito.anyString())).thenReturn(Optional.of(retriever));
        Mockito.when(converterRepository.getConverter(Mockito.anyString())).thenReturn(Optional.of(converter));
        JsonNode json = mapper.valueToTree(geoImportBody);
        ((ObjectNode) json.get("dataSource")).put("type", "invalidType");
        ((ObjectNode) json).set("metadata", null);
        geoImportBody.setDryRun(false);

        this.mockMvc.perform(post(BASE_PATH + "/georesources")
                .contentType(ContentType.APPLICATION_JSON.getMimeType())
                .content(json.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(MockMvcResultMatchers.content().contentType(ContentType.APPLICATION_JSON.getMimeType()))
                .andExpect(jsonPath("$.code").value(HttpStatus.BAD_REQUEST.value()));
    }

    @Test
    @DisplayName("Test importGeoresource responds with 400 status code for ImportParameterException")
    public void testImportGeoresourceForImportParameterException() throws Exception {
        prepareMocks();

        Mockito.when(retriever.retrieveDataset(Mockito.any(DataSourceDefinitionType.class)))
                .thenThrow(new ImportParameterException("Missing parameter: testParam"));
        Mockito.when(retrieverRepository.getDataSourceRetriever(Mockito.anyString())).thenReturn(Optional.of(retriever));
        Mockito.when(converterRepository.getConverter(Mockito.anyString())).thenReturn(Optional.of(converter));
        geoImportBody.setDryRun(false);

        this.mockMvc.perform(post(BASE_PATH + "/georesources")
                .contentType(ContentType.APPLICATION_JSON.getMimeType())
                .content(mapper.writeValueAsString(geoImportBody)))
                .andExpect(status().isBadRequest())
                .andExpect(MockMvcResultMatchers.content().contentType(ContentType.APPLICATION_JSON.getMimeType()))
                .andExpect(jsonPath("$.code").value(HttpStatus.BAD_REQUEST.value()));
    }

    @Test
    @DisplayName("Test importGeoresource responds with 500 status code for DataSourceRetrieverException")
    public void testImportGeoresourceForDataSourceRetrieverException() throws Exception {
        prepareMocks();
        Mockito.when(retriever.retrieveDataset(Mockito.any(DataSourceDefinitionType.class)))
                .thenThrow(new DataSourceRetrieverException("Error while fetching data."));
        Mockito.when(retrieverRepository.getDataSourceRetriever(Mockito.anyString())).thenReturn(Optional.of(retriever));
        Mockito.when(converterRepository.getConverter(Mockito.anyString())).thenReturn(Optional.of(converter));
        geoImportBody.setDryRun(false);

        this.mockMvc.perform(post(BASE_PATH + "/georesources")
                .contentType(ContentType.APPLICATION_JSON.getMimeType())
                .content(mapper.writeValueAsString(geoImportBody)))
                .andExpect(status().isInternalServerError())
                .andExpect(MockMvcResultMatchers.content().contentType(ContentType.APPLICATION_JSON.getMimeType()))
                .andExpect(jsonPath("$.code").value(HttpStatus.INTERNAL_SERVER_ERROR.value()));
    }

    @Test
    @DisplayName("Test importGeoresource responds with 500 status code for RestClientException")
    public void testImportGeoresourceForRestClientException() throws Exception {
        prepareMocks();
        Mockito.when(apiClient.addGeoresourceAsBodyWithHttpInfo(Mockito.any()))
                .thenThrow(new RestClientException("Error while requesting DataManagement API"));
        Mockito.when(retrieverRepository.getDataSourceRetriever(Mockito.anyString())).thenReturn(Optional.of(retriever));
        Mockito.when(converterRepository.getConverter(Mockito.anyString())).thenReturn(Optional.of(converter));
        geoImportBody.setDryRun(false);

        this.mockMvc.perform(post(BASE_PATH + "/georesources")
                .contentType(ContentType.APPLICATION_JSON.getMimeType())
                .content(mapper.writeValueAsString(geoImportBody)))
                .andExpect(status().isInternalServerError())
                .andExpect(MockMvcResultMatchers.content().contentType(ContentType.APPLICATION_JSON.getMimeType()))
                .andExpect(jsonPath("$.code").value(HttpStatus.INTERNAL_SERVER_ERROR.value()));
    }

    @Test
    @DisplayName("Test updateGeoresource responds with 201 status code")
    public void testUpdateGeoresource() throws Exception {
        prepareMocks();
        Mockito.when(retrieverRepository.getDataSourceRetriever(Mockito.anyString())).thenReturn(Optional.of(retriever));
        Mockito.when(converterRepository.getConverter(Mockito.anyString())).thenReturn(Optional.of(converter));
        geoUpdateBody.setDryRun(false);

        this.mockMvc.perform(post(BASE_PATH + "/georesources/update")
                .contentType(ContentType.APPLICATION_JSON.getMimeType())
                .content(mapper.writeValueAsString(geoUpdateBody)))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.content().contentType(ContentType.APPLICATION_JSON.getMimeType()))
                .andExpect(jsonPath("$.uri").value(RESOURCE_ID));
    }

    @Test
    @DisplayName("Test updateGeoresource dry run responds with 201 status code and resource uri is empty")
    public void testUpdateGeoresourceDryRun() throws Exception {
        prepareMocks();
        Mockito.when(retrieverRepository.getDataSourceRetriever(Mockito.anyString())).thenReturn(Optional.of(retriever));
        Mockito.when(converterRepository.getConverter(Mockito.anyString())).thenReturn(Optional.of(converter));
        geoUpdateBody.setDryRun(true);

        this.mockMvc.perform(post(BASE_PATH + "/georesources/update")
                .contentType(ContentType.APPLICATION_JSON.getMimeType())
                .content(mapper.writeValueAsString(geoUpdateBody)))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.content().contentType(ContentType.APPLICATION_JSON.getMimeType()))
                .andExpect(jsonPath("$.uri").isEmpty());
    }

    @Test
    @DisplayName("Test updateGeoresource responds with 400 status code for non valid request content")
    public void testUpdateGeoresourceForNonValidRequestContent() throws Exception {
        prepareMocks();
        Mockito.when(retrieverRepository.getDataSourceRetriever(Mockito.anyString())).thenReturn(Optional.of(retriever));
        Mockito.when(converterRepository.getConverter(Mockito.anyString())).thenReturn(Optional.of(converter));
        JsonNode json = mapper.valueToTree(geoUpdateBody);
        ((ObjectNode) json.get("dataSource")).put("type", "invalidType");
        geoUpdateBody.setDryRun(false);

        this.mockMvc.perform(post(BASE_PATH + "/georesources/update")
                .contentType(ContentType.APPLICATION_JSON.getMimeType())
                .content(json.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(MockMvcResultMatchers.content().contentType(ContentType.APPLICATION_JSON.getMimeType()))
                .andExpect(jsonPath("$.code").value(HttpStatus.BAD_REQUEST.value()));
    }

    @Test
    @DisplayName("Test updateGeoresource responds with 400 status code for ImportParameterException")
    public void testUpdateGeoresourceForImportParameterException() throws Exception {
        prepareMocks();

        Mockito.when(retriever.retrieveDataset(Mockito.any(DataSourceDefinitionType.class)))
                .thenThrow(new ImportParameterException("Missing parameter: testParam"));
        Mockito.when(retrieverRepository.getDataSourceRetriever(Mockito.anyString())).thenReturn(Optional.of(retriever));
        Mockito.when(converterRepository.getConverter(Mockito.anyString())).thenReturn(Optional.of(converter));
        geoUpdateBody.setDryRun(false);

        this.mockMvc.perform(post(BASE_PATH + "/georesources/update")
                .contentType(ContentType.APPLICATION_JSON.getMimeType())
                .content(mapper.writeValueAsString(geoUpdateBody)))
                .andExpect(status().isBadRequest())
                .andExpect(MockMvcResultMatchers.content().contentType(ContentType.APPLICATION_JSON.getMimeType()))
                .andExpect(jsonPath("$.code").value(HttpStatus.BAD_REQUEST.value()));
    }

    @Test
    @DisplayName("Test updateGeoresource responds with 500 status code for DataSourceRetrieverException")
    public void testUpdateGeoresourceForDataSourceRetrieverException() throws Exception {
        prepareMocks();
        Mockito.when(retriever.retrieveDataset(Mockito.any(DataSourceDefinitionType.class)))
                .thenThrow(new DataSourceRetrieverException("Error while fetching data."));
        Mockito.when(retrieverRepository.getDataSourceRetriever(Mockito.anyString())).thenReturn(Optional.of(retriever));
        Mockito.when(converterRepository.getConverter(Mockito.anyString())).thenReturn(Optional.of(converter));
        geoUpdateBody.setDryRun(false);

        this.mockMvc.perform(post(BASE_PATH + "/georesources/update")
                .contentType(ContentType.APPLICATION_JSON.getMimeType())
                .content(mapper.writeValueAsString(geoUpdateBody)))
                .andExpect(status().isInternalServerError())
                .andExpect(MockMvcResultMatchers.content().contentType(ContentType.APPLICATION_JSON.getMimeType()))
                .andExpect(jsonPath("$.code").value(HttpStatus.INTERNAL_SERVER_ERROR.value()));
    }

    @Test
    @DisplayName("Test updateGeoresource responds with 500 status code for RestClientException")
    public void testUpdateGeoresourceForRestClientException() throws Exception {
        prepareMocks();
        Mockito.when(apiClient.updateGeoresourceAsBodyWithHttpInfo(Mockito.anyString(), Mockito.any(GeoresourcePUTInputType.class)))
                .thenThrow(new RestClientException("Error while requesting DataManagement API"));
        Mockito.when(retrieverRepository.getDataSourceRetriever(Mockito.anyString())).thenReturn(Optional.of(retriever));
        Mockito.when(converterRepository.getConverter(Mockito.anyString())).thenReturn(Optional.of(converter));
        geoUpdateBody.setDryRun(false);

        this.mockMvc.perform(post(BASE_PATH + "/georesources/update")
                .contentType(ContentType.APPLICATION_JSON.getMimeType())
                .content(mapper.writeValueAsString(geoUpdateBody)))
                .andExpect(status().isInternalServerError())
                .andExpect(MockMvcResultMatchers.content().contentType(ContentType.APPLICATION_JSON.getMimeType()))
                .andExpect(jsonPath("$.code").value(HttpStatus.INTERNAL_SERVER_ERROR.value()));
    }

    private static ImportGeoresourcePOSTInputType createGeoresourceImportType() {
        ImportGeoresourcePOSTInputType geoImport = new ImportGeoresourcePOSTInputType();

        GeoresourcePOSTInputType geoPostBody = new GeoresourcePOSTInputType();
        geoPostBody.setDatasetName("testDataset");

        PeriodOfValidityType pov = new PeriodOfValidityType();
        pov.setStartDate(LocalDate.now());
        pov.setEndDate(LocalDate.now());
        geoPostBody.setPeriodOfValidity(pov);

        CommonMetadataType meta = new CommonMetadataType();
        meta.setDescription("metadataDescription");
        meta.setSridEPSG(BigDecimal.valueOf(45326));
        meta.setDatasource("metadataDatasource");
        meta.setContact("metadataContact");
        meta.setUpdateInterval(CommonMetadataType.UpdateIntervalEnum.ARBITRARY);
        geoPostBody.setMetadata(meta);

        geoImport.setGeoresourcePostBody(geoPostBody);

        DataSourceDefinitionType dataSource = new DataSourceDefinitionType();
        dataSource.setType(DataSourceDefinitionType.TypeEnum.DB);
        geoImport.setDataSource(dataSource);

        ConverterDefinitionType converter = new ConverterDefinitionType();
        converter.setName("testConverter");
        converter.setMimeType("application/xml");
        geoImport.setConverter(converter);

        SpatialResourcePropertyMappingType mapping = new SpatialResourcePropertyMappingType();
        mapping.setIdentifierProperty("idProp");
        mapping.setNameProperty("nameProp");
        mapping.setKeepAttributes(false);
        mapping.setKeepMissingOrNullValueAttributes(true);
        geoImport.setPropertyMapping(mapping);

        return geoImport;
    }

    private static UpdateGeoresourcePOSTInputType createGeoresourceUpdateType() {
        UpdateGeoresourcePOSTInputType geoUpdate = new UpdateGeoresourcePOSTInputType();

        geoUpdate.setGeoresourceId(RESOURCE_ID);

        GeoresourcePUTInputType geoPutBody = new GeoresourcePUTInputType();
        PeriodOfValidityType pov = new PeriodOfValidityType();
        pov.setStartDate(LocalDate.now());
        pov.setEndDate(LocalDate.now());
        geoPutBody.setPeriodOfValidity(pov);

        geoUpdate.setGeoresourcePutBody(geoPutBody);

        ConverterDefinitionType converter = new ConverterDefinitionType();
        converter.setName("testConverter");
        converter.setMimeType("application/xml");
        geoUpdate.setConverter(converter);

        DataSourceDefinitionType dataSource = new DataSourceDefinitionType();
        dataSource.setType(DataSourceDefinitionType.TypeEnum.DB);
        geoUpdate.setDataSource(dataSource);

        SpatialResourcePropertyMappingType mapping = new SpatialResourcePropertyMappingType();
        mapping.setIdentifierProperty("idProp");
        mapping.setNameProperty("nameProp");
        mapping.setKeepAttributes(false);
        mapping.setKeepMissingOrNullValueAttributes(true);
        geoUpdate.setPropertyMapping(mapping);

        return geoUpdate;
    }

    private void prepareMocks() throws ConverterException, ImportParameterException, JacksonException, DataSourceRetrieverException {
        Mockito.when(retriever.retrieveDataset(Mockito.any(DataSourceDefinitionType.class)))
                .thenReturn(Mockito.mock(Dataset.class));

        Mockito.when(converter.convertSpatialResources(
                Mockito.any(ConverterDefinitionType.class),
                Mockito.any(Dataset.class),
                Mockito.any(SpatialResourcePropertyMappingType.class)))
                .thenReturn(Arrays.asList(new SpatialResource()));
        
        HttpHeaders headers = new HttpHeaders();
        headers.add("location", RESOURCE_ID);
        Mockito.when(apiClient.addGeoresourceAsBodyWithHttpInfo(Mockito.any(GeoresourcePOSTInputType.class)))
                .thenReturn(new ResponseEntity<>(headers, HttpStatus.CREATED));
        Mockito.when(apiClient.updateGeoresourceAsBodyWithHttpInfo(Mockito.anyString(), Mockito.any(GeoresourcePUTInputType.class)))
                .thenReturn(new ResponseEntity<Void>(headers, HttpStatus.OK));

        Mockito.when(encoder.encodeSpatialResourcesAsString(Mockito.anyList())).thenReturn("");
        Mockito.when(validator.isValid(Mockito.any(SpatialResource.class))).thenReturn(true);
    }
}
