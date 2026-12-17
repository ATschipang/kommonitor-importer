package org.n52.kommonitor.importer.api.analysis;

import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.geotools.api.feature.simple.SimpleFeatureType;
import org.geotools.feature.DefaultFeatureCollection;
import org.geotools.feature.simple.SimpleFeatureBuilder;
import org.geotools.feature.simple.SimpleFeatureTypeBuilder;
import org.geotools.geometry.jts.ReferencedEnvelope;
import org.geotools.geopkg.FeatureEntry;
import org.geotools.geopkg.GeoPackage;
import org.geotools.referencing.CRS;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.n52.kommonitor.datamanagement.api.client.GeoresourcesApi;
import org.n52.kommonitor.datamanagement.api.client.IndicatorsApi;
import org.n52.kommonitor.datamanagement.api.client.SpatialUnitsApi;
import org.n52.kommonitor.importer.analysis.AnalysisBudget;
import org.n52.kommonitor.importer.analysis.AnalysisModels;
import org.n52.kommonitor.importer.analysis.AnalysisModels.PreviewRequest;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Reference;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Request;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Source;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Target;
import org.n52.kommonitor.importer.analysis.AnalysisRejectedException;
import org.n52.kommonitor.importer.analysis.AnalysisTargetAccess;
import org.n52.kommonitor.importer.analysis.PreviewService;
import org.n52.kommonitor.importer.analysis.SourceInspector;
import org.n52.kommonitor.importer.api.AnalysisApiController;
import org.n52.kommonitor.importer.api.UploadApiController;
import org.n52.kommonitor.importer.converter.APIFeaturesConverter;
import org.n52.kommonitor.importer.converter.AbstractConverter;
import org.n52.kommonitor.importer.converter.ConverterRepository;
import org.n52.kommonitor.importer.converter.GeoJsonConverter;
import org.n52.kommonitor.importer.converter.GeopackageConverter;
import org.n52.kommonitor.importer.converter.ShapeConverter;
import org.n52.kommonitor.importer.converter.TableConverter_indicator;
import org.n52.kommonitor.importer.converter.WFSv1Converter;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.entities.IndicatorValue;
import org.n52.kommonitor.importer.entities.SpatialResource;
import org.n52.kommonitor.importer.io.datasource.DataSourceRetrieverRepository;
import org.n52.kommonitor.importer.io.datasource.FileRetriever;
import org.n52.kommonitor.importer.io.datasource.HttpRetriever;
import org.n52.kommonitor.importer.io.file.FileStorageService;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.DataSourceDefinitionType;
import org.n52.kommonitor.models.IndicatorPropertyMappingType;
import org.n52.kommonitor.models.ParameterValueType;
import org.n52.kommonitor.models.PermissionLevelType;
import org.n52.kommonitor.models.SpatialResourcePropertyMappingType;
import org.n52.kommonitor.models.SpatialUnitOverviewType;
import org.n52.kommonitor.models.TimeseriesMappingType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

public class AnalysisSessionServiceTest {

    @TempDir
    Path directory;

    private FileStorageService storage;
    private AnalysisSessionService sessions;
    private DataSourceRetrieverRepository retrievers;
    private ConverterRepository converters;
    private AnalysisTargetAccess access;
    private final ObjectMapper mapper =
            JsonMapper.builder().findAndAddModules().build();
    private final MutableClock clock = new MutableClock();

    static class MutableClock extends Clock {

        Instant now = Instant.parse("2026-10-23T10:00:00Z");

        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        public Clock withZone(ZoneId zone) {
            return this;
        }

        public Instant instant() {
            return now;
        }
    }

    @BeforeEach
    void setup() throws Exception {
        storage = new FileStorageService();
        storage.setOwnerScopedUploads(true);
        storage.setFileStorageLocation(directory.toString());
        storage.afterPropertiesSet();
        retrievers = mock(DataSourceRetrieverRepository.class);
        converters = mock(ConverterRepository.class);
        GeometryHelper geometry = new GeometryHelper();
        geometry.afterPropertiesSet();
        ImportMonitor monitor = new ImportMonitor();
        FeatureDecoder decoder = new FeatureDecoder(geometry, monitor);
        for (AbstractConverter converter : List.of(
                new TableConverter_indicator(decoder),
                new GeoJsonConverter(decoder),
                new APIFeaturesConverter(decoder),
                new WFSv1Converter(decoder),
                new ShapeConverter(decoder),
                new GeopackageConverter(decoder))) {
            converter.afterPropertiesSet();
            when(converters.getConverter(converter.getName())).thenReturn(Optional.of(converter));
        }
        SourceInspector inspector = new SourceInspector(converters);
        access = mock(AnalysisTargetAccess.class);
        when(access.reference(any())).thenReturn(new Reference());
        when(access.referenceWithGeometry(any())).thenReturn(new Reference());
        sessions = new AnalysisSessionService(
                storage,
                retrievers,
                inspector,
                new PreviewService(converters, inspector, monitor, mapper),
                mapper,
                clock,
                access);
    }

    @AfterEach
    void clearRequest() {
        RequestContextHolder.resetRequestAttributes();
        SecurityContextHolder.clearContext();
    }

    private Request request() {
        Request request = new Request();
        request.target = new Target("INDICATOR", "indicator", "spatial-unit");
        request.converter = new ConverterDefinitionType()
                .name("Tabelle_Zeitreihe_zu_Indikator")
                .mimeType("text/csv")
                .encoding("UTF-8")
                .parameters(new ArrayList<>(
                        List.of(new ParameterValueType().name("Trennzeichen").value(";"))));
        return request;
    }

    @Test
    @DisplayName("Test denied early target never reads or stores source")
    void testDeniedEarlyTargetNeverReadsOrStoresSource() throws Exception {
        MockMultipartFile upload =
                spy(new MockMultipartFile("file", "source.csv", "text/csv", "id;value\n001;1\n".getBytes()));
        doThrow(new AnalysisRejectedException(403, "TARGET_FORBIDDEN", "Write permission required"))
                .when(access)
                .requireWrite(any());
        Assertions.assertEquals(
                403,
                Assertions.assertThrows(
                                AnalysisRejectedException.class, () -> sessions.analyze("alice", request(), upload))
                        .getStatus());
        verify(upload, never()).getInputStream();
        Assertions.assertEquals(0, storage.getAll().size());
    }

    @Test
    @DisplayName("Test multipart 403 leaves existing storage bytes and names unchanged")
    void testMultipart403LeavesExistingStorageBytesAndNamesUnchanged() throws Exception {
        Files.writeString(directory.resolve("source.csv"), "existing source");
        Files.writeString(directory.resolve("other.csv"), "other source");
        doThrow(new AnalysisRejectedException(403, "TARGET_FORBIDDEN", "Write permission required"))
                .when(access)
                .requireWrite(any());
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        new AnalysisApiController(sessions))
                .build();
        mvc.perform(MockMvcRequestBuilders.multipart("/importer/analysis")
                        .file(new MockMultipartFile(
                                "request", "", "application/json", mapper.writeValueAsBytes(request())))
                        .file(new MockMultipartFile("file", "source.csv", "text/csv", "replacement".getBytes()))
                        .principal(() -> "alice"))
                .andExpect(MockMvcResultMatchers.status()
                        .isForbidden());
        Assertions.assertEquals("existing source", Files.readString(directory.resolve("source.csv")));
        Assertions.assertEquals("other source", Files.readString(directory.resolve("other.csv")));
        try (Stream<Path> entries = Files.walk(directory)) {
            Set<String> names = entries.filter(path -> !path.equals(directory))
                    .map(directory::relativize)
                    .map(Path::toString)
                    .collect(Collectors.toSet());
            Assertions.assertEquals(Set.of("uploads", "releases", "source.csv", "other.csv"), names);
        }
        verifyNoInteractions(retrievers);
    }

    @Test
    @DisplayName("Test multipart analysis uses selected GeoPackage layer and its own columns")
    void testMultipartAnalysisUsesSelectedGeoPackageLayerAndItsOwnColumns() throws Exception {
        Path file = directory.resolve("two-layers.gpkg");
        try (GeoPackage gpkg = new GeoPackage(file.toFile())) {
            gpkg.init();
            for (String layer : List.of("A", "B")) {
                SimpleFeatureTypeBuilder schema = new SimpleFeatureTypeBuilder();
                schema.setName(layer);
                schema.setCRS(CRS.decode("EPSG:4326", true));
                schema.add("geom", Point.class);
                schema.add("id_" + layer, String.class);
                schema.add("value_" + layer, String.class);
                SimpleFeatureType type = schema.buildFeatureType();
                SimpleFeatureBuilder feature = new SimpleFeatureBuilder(type);
                feature.add(new GeometryFactory()
                        .createPoint(new Coordinate(7, 51)));
                feature.add("key-" + layer);
                feature.add("value-" + layer);
                DefaultFeatureCollection collection = new DefaultFeatureCollection(null, type);
                collection.add(feature.buildFeature("1"));
                FeatureEntry entry = new FeatureEntry();
                entry.setTableName(layer);
                entry.setBounds(new ReferencedEnvelope(
                        7, 7, 51, 51, type.getCoordinateReferenceSystem()));
                gpkg.create(entry, type);
                try (Connection connection = gpkg.getDataSource().getConnection();
                        Statement statement = connection.createStatement()) {
                    statement.executeUpdate("INSERT INTO " + layer + " (id_" + layer + ",value_" + layer
                            + ") VALUES ('key-" + layer + "','value-" + layer + "')");
                }
            }
        }
        byte[] bytes = Files.readAllBytes(file);
        for (String layer : List.of("A", "B")) {
            Request request = request();
            request.converter = new ConverterDefinitionType()
                    .name("Geopackage (*.gpkg)")
                    .mimeType("application/geopackage+sqlite3")
                    .parameters(List.of(new ParameterValueType().name("Layer").value(layer)));
            Map<String, Object> result = sessions.analyze(
                    "alice",
                    request,
                    new MockMultipartFile("file", "selected.gpkg", "application/geopackage+sqlite3", bytes));
            JsonNode json = mapper.valueToTree(result);
            Assertions.assertEquals(layer, json.path("selectedStructure").asText());
            JsonNode columns = json.path("structures").get(0).path("columns");
            Assertions.assertTrue(columns.toString().contains("id_" + layer));
            Assertions.assertFalse(columns.toString().contains("id_" + (layer.equals("A") ? "B" : "A")));
            Assertions.assertEquals(
                    "key-" + layer,
                    json.path("sampleRows")
                            .get(0)
                            .path("values")
                            .path("id_" + layer)
                            .asText());
            sessions.delete("alice", (String) result.get("analysisId"));
        }
    }

    @Test
    @DisplayName("Test converter parameters control encoding separator and workbook sheet")
    void testConverterParametersControlEncodingSeparatorAndWorkbookSheet() throws Exception {
        Request request = request();
        request.converter
                .encoding("windows-1252")
                .encodingMethod(ConverterDefinitionType.EncodingMethodEnum.MANUAL)
                .parameters(
                        List.of(new ParameterValueType().name("Trennzeichen").value("|")));
        Map<String, Object> result = sessions.analyze(
                "alice",
                request,
                new MockMultipartFile(
                        "file",
                        "encoding.csv",
                        "text/csv",
                        "id|name\n001|Münster\n".getBytes(Charset.forName("windows-1252"))));
        Assertions.assertEquals(
                "Münster",
                mapper.valueToTree(result)
                        .path("sampleRows")
                        .get(0)
                        .path("values")
                        .path("name")
                        .asText());
        Assertions.assertEquals("|", result.get("separator"));
        sessions.delete("alice", (String) result.get("analysisId"));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (XSSFWorkbook workbook = new XSSFWorkbook()) {
            for (String name : List.of("first", "selected")) {
                XSSFSheet sheet = workbook.createSheet(name);
                sheet.createRow(0).createCell(0).setCellValue("id_" + name);
                sheet.createRow(1).createCell(0).setCellValue(name);
            }
            workbook.write(output);
        }
        request.converter
                .mimeType("application/excel-spreadsheet")
                .parameters(
                        List.of(new ParameterValueType().name("Worksheet").value("selected")));
        result = sessions.analyze(
                "alice",
                request,
                new MockMultipartFile("file", "sheets.xlsx", "application/excel-spreadsheet", output.toByteArray()));
        Assertions.assertEquals("selected", result.get("selectedStructure"));
        Assertions.assertEquals(
                "selected",
                mapper.valueToTree(result)
                        .path("sampleRows")
                        .get(0)
                        .path("values")
                        .path("id_selected")
                        .asText());
    }

    @Test
    @DisplayName("Test shapefile candidates use target extent without setting CRS and reject wrong PRJ")
    void testShapefileCandidatesUseTargetExtentWithoutSettingCrsAndRejectWrongPrj() throws Exception {
        SpatialUnitsApi spatial = mock(SpatialUnitsApi.class);
        IndicatorsApi indicators = mock(IndicatorsApi.class);
        GeoresourcesApi geo = mock(GeoresourcesApi.class);
        when(spatial.getSpatialUnitsById("s"))
                .thenReturn(new SpatialUnitOverviewType().userPermissions(List.of(PermissionLevelType.EDITOR)));
        AnalysisTargetAccess realAccess = new AnalysisTargetAccess(indicators, spatial, geo, mapper);
        SourceInspector inspector = new SourceInspector(converters);
        ImportMonitor monitor = new ImportMonitor();
        sessions = new AnalysisSessionService(
                storage,
                retrievers,
                inspector,
                new PreviewService(converters, inspector, monitor, mapper),
                mapper,
                clock,
                realAccess);
        byte[] original =
                getClass().getResourceAsStream("/shape-utm32.zip").readAllBytes();
        Request request = request();
        request.target = new Target("SPATIAL_UNIT", "s", null);
        request.converter = new ConverterDefinitionType()
                .name("Shapefile (ZIP-Ordner mit .shp, .dbf, .prj)")
                .mimeType("application/zip")
                .parameters(new ArrayList<>());
        double[] extent;
        try (AnalysisModels.Document doc = inspector.inspect(original, request.converter)) {
            double[] e = doc.extent;
            ReferencedEnvelope bounds = new ReferencedEnvelope(
                            e[0], e[2], e[1], e[3], CRS.decode("EPSG:25832", true))
                    .transform(CRS.decode("EPSG:4326", true), true, 20);
            extent = new double[] {
                bounds.getMinX() - .01, bounds.getMinY() - .01, bounds.getMaxX() + .01, bounds.getMaxY() + .01
            };
        }
        byte[] missingPrj = replacePrj(original, null);
        for (int mode = 0; mode < 4; mode++) {
            double[] target = mode == 1
                    ? new double[] {-180, -85, 180, 85}
                    : mode == 2 ? new double[] {-80, -70, -79, -69} : extent;
            when(spatial.getAllSpatialUnitFeaturesById("s", null)).thenReturn(targetFeatures(target));
            byte[] input = mode == 3
                    ? replacePrj(
                            original,
                            org.geotools
                                    .referencing
                                    .CRS
                                    .decode("EPSG:4326", true)
                                    .toWKT())
                    : missingPrj;
            Map<String, Object> result = sessions.analyze(
                    "alice", request, new MockMultipartFile("file", "crs.zip", "application/zip", input));
            JsonNode json = mapper.valueToTree(result);
            JsonNode candidates = json.path("crsCandidates");
            Assertions.assertEquals(5, candidates.size());
            Assertions.assertEquals(
                    List.of("EPSG:25832", "EPSG:4326", "EPSG:3857", "EPSG:31466", "EPSG:31467"),
                    mapper.convertValue(
                            candidates.findValues("code"),
                            new TypeReference<List<String>>() {}));
            long fits = StreamSupport.stream(candidates.spliterator(), false)
                    .filter(c -> c.path("fits").asBoolean())
                    .count();
            if (mode == 0 || mode == 3) {
                Assertions.assertEquals(1, fits);
                Assertions.assertEquals("EPSG:25832", json.path("crsSuggestion").asText());
            } else {
                if (mode == 2) {
                    Assertions.assertEquals(0, fits);
                } else {
                    Assertions.assertTrue(fits > 1);
                }
                Assertions.assertTrue(json.path("crsSuggestion").isNull());
            }
            Assertions.assertTrue(candidates.findValues("reason").stream()
                    .allMatch(v -> !v.asText().isBlank()));
            Assertions.assertTrue(json.path("findings").toString().contains("CRS_CANDIDATE"));
            Assertions.assertEquals(mode == 3 ? "EPSG:4326" : null, result.get("crs"));
            Assertions.assertTrue(request.converter.getParameters().isEmpty());
            sessions.delete("alice", (String) result.get("analysisId"));
        }
        verify(spatial, times(4)).getAllSpatialUnitFeaturesById("s", null);
        verifyNoInteractions(indicators, geo);
    }

    private byte[] targetFeatures(double[] e) throws Exception {
        String polygon =
                "{\"type\":\"FeatureCollection\",\"features\":[{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[[[%s,%s],[%s,%s],[%s,%s],[%s,%s],[%s,%s]]]}}]}";
        return String.format(Locale.ROOT, polygon, e[0], e[1], e[2], e[1], e[2], e[3], e[0], e[3], e[0], e[1])
                .getBytes(StandardCharsets.UTF_8);
    }

    private byte[] replacePrj(byte[] original, String prj) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output);
                ZipInputStream input = new ZipInputStream(new ByteArrayInputStream(original))) {
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                if (entry.getName().endsWith(".prj")) {
                    if (prj == null) {
                        continue;
                    }
                    zip.putNextEntry(new ZipEntry(entry.getName()));
                    zip.write(prj.getBytes(StandardCharsets.UTF_8));
                } else {
                    zip.putNextEntry(new ZipEntry(entry.getName()));
                    input.transferTo(zip);
                }
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }

    @Test
    @DisplayName("Test preview rechecks stored target and rejects revoked write permission")
    void testPreviewRechecksStoredTargetAndRejectsRevokedWritePermission() throws Exception {
        Request request = request();
        Map<String, Object> response = sessions.analyze(
                "alice",
                request,
                new MockMultipartFile(
                        "file", "source.csv", "text/csv", "ags;datum;wert\n001;2025-01-01;12\n".getBytes()));
        doThrow(new AnalysisRejectedException(403, "TARGET_FORBIDDEN", "Write permission required"))
                .when(access)
                .requireWrite(request.target);
        PreviewRequest preview = new PreviewRequest();
        preview.converter = request.converter;
        Assertions.assertEquals(
                403,
                Assertions.assertThrows(
                                AnalysisRejectedException.class,
                                () -> sessions.preview("alice", (String) response.get("analysisId"), preview))
                        .getStatus());
        verify(access, times(2)).requireWrite(request.target);
    }

    @Test
    @DisplayName("Test new targets use verified token in worker and recheck creation rights before preview")
    void testNewTargetsUseVerifiedTokenInWorkerAndRecheckCreationRightsBeforePreview() throws Exception {
        IndicatorsApi indicators = mock(IndicatorsApi.class);
        SpatialUnitsApi spatial = mock(SpatialUnitsApi.class);
        GeoresourcesApi geo = mock(GeoresourcesApi.class);
        AnalysisTargetAccess realAccess = new AnalysisTargetAccess(indicators, spatial, geo, mapper);
        ImportMonitor monitor = new ImportMonitor();
        SourceInspector inspector = new SourceInspector(converters);
        sessions = new AnalysisSessionService(
                storage,
                retrievers,
                inspector,
                new PreviewService(converters, inspector, monitor, mapper),
                mapper,
                clock,
                realAccess);
        AnalysisApiController controller = new AnalysisApiController(sessions);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
                .build();
        for (String type : List.of("SPATIAL_UNIT", "GEORESOURCE")) {
            Request request = request();
            request.target = new Target(type, null, null);
            for (String role : List.of(
                    "kommonitor-creator",
                    "kommune.unit-resources-creator",
                    "kommune.client-resources-creator",
                    "kommune-viewer",
                    "kommune-editor")) {
                JwtAuthenticationToken token = creationToken(role);
                SecurityContextHolder.getContext()
                        .setAuthentication(token);
                MockHttpServletResponse response = mvc.perform(
                                MockMvcRequestBuilders.multipart(
                                                "/importer/analysis")
                                        .file(new MockMultipartFile(
                                                "request", "", "application/json", mapper.writeValueAsBytes(request)))
                                        .file(new MockMultipartFile(
                                                "file",
                                                "creation.csv",
                                                "text/csv",
                                                "ags;datum;wert\n001;2025-01-01;12\n".getBytes()))
                                        .principal(token))
                        .andReturn()
                        .getResponse();
                boolean allowed = role.equals("kommonitor-creator") || role.endsWith("resources-creator");
                Assertions.assertEquals(allowed ? 201 : 403, response.getStatus(), type + " " + role);
                if (!allowed) {
                    continue;
                }
                String id = mapper.readTree(response.getContentAsByteArray())
                        .path("analysisId")
                        .asText();
                PreviewRequest preview = new PreviewRequest();
                preview.converter = request.converter;
                preview.indicatorPropertyMapping = new IndicatorPropertyMappingType()
                        .spatialReferenceKeyProperty("ags")
                        .keepMissingOrNullValueIndicator(false)
                        .timeseriesMappings(List.of(new TimeseriesMappingType()
                                .indicatorValueProperty("wert")
                                .timestampProperty("datum")));
                mvc.perform(MockMvcRequestBuilders.post(
                                        "/importer/analysis/" + id + "/preview")
                                .contentType("application/json")
                                .content(mapper.writeValueAsBytes(preview))
                                .principal(token))
                        .andExpect(MockMvcResultMatchers.status()
                                .isOk());
                JwtAuthenticationToken viewer = creationToken("kommune-viewer");
                SecurityContextHolder.getContext()
                        .setAuthentication(viewer);
                mvc.perform(MockMvcRequestBuilders.post(
                                        "/importer/analysis/" + id + "/preview")
                                .contentType("application/json")
                                .content(mapper.writeValueAsBytes(preview))
                                .principal(viewer))
                        .andExpect(MockMvcResultMatchers.status()
                                .isForbidden());
                sessions.delete("alice", id);
            }
        }
        SecurityContextHolder.clearContext();
        mvc.perform(MockMvcRequestBuilders.post("/importer/analysis")
                        .contentType("application/json")
                        .content(mapper.writeValueAsBytes(request())))
                .andExpect(MockMvcResultMatchers.status()
                        .isUnauthorized());
        verifyNoInteractions(indicators, spatial, geo);
    }

    private JwtAuthenticationToken creationToken(
            String role) {
        Jwt jwt = Jwt.withTokenValue("test-token")
                .header("alg", "RS256")
                .subject("alice")
                .claim("realm_access", Map.of("roles", List.of(role)))
                .build();
        return new JwtAuthenticationToken(
                jwt, List.of());
    }

    @Test
    @DisplayName("Test rejects XLS with explicit code and disabled controller returns 404 for all routes")
    void testRejectsXlsWithExplicitCodeAndDisabledControllerReturns404ForAllRoutes() throws Exception {
        AnalysisRejectedException failure = Assertions.assertThrows(
                AnalysisRejectedException.class,
                () -> sessions.analyze(
                        "alice",
                        request(),
                        new MockMultipartFile("file", "old.xls", "application/excel-spreadsheet", new byte[] {1})));
        Assertions.assertEquals("XLS_NOT_SUPPORTED", failure.getCode());
        Assertions.assertEquals(400, failure.getStatus());
        AnalysisApiController controller = new AnalysisApiController(sessions);
        ReflectionTestUtils.setField(controller, "enabled", false);
        Assertions.assertEquals(
                404,
                Assertions.assertThrows(
                                ResponseStatusException.class, () -> controller.analyze(request(), () -> "alice"))
                        .getStatusCode()
                        .value());
        Assertions.assertEquals(
                404,
                Assertions.assertThrows(
                                ResponseStatusException.class,
                                () -> controller.analyzeUpload(request(), null, () -> "alice"))
                        .getStatusCode()
                        .value());
        Assertions.assertEquals(
                404,
                Assertions.assertThrows(
                                ResponseStatusException.class,
                                () -> controller.preview("id", new PreviewRequest(), () -> "alice"))
                        .getStatusCode()
                        .value());
        Assertions.assertEquals(
                404,
                Assertions.assertThrows(ResponseStatusException.class, () -> controller.delete("id", () -> "alice"))
                        .getStatusCode()
                        .value());
        ResponseEntity<Map<String, Object>> body = controller.failure(AnalysisBudget.timeout());
        Assertions.assertEquals(422, body.getStatusCode().value());
        Assertions.assertEquals("ANALYSIS_TIMEOUT", body.getBody().get("code"));
    }

    @Test
    @DisplayName("Test disabled analysis keeps existing upload route and storage semantics")
    void testDisabledAnalysisKeepsExistingUploadRouteAndStorageSemantics() throws Exception {
        AnalysisApiController analysis = new AnalysisApiController(sessions);
        ReflectionTestUtils.setField(analysis, "enabled", false);
        UploadApiController upload =
                new UploadApiController(mapper, new MockHttpServletRequest());
        ReflectionTestUtils.setField(upload, "storageService", storage);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(analysis, upload)
                .build();
        mvc.perform(MockMvcRequestBuilders.post("/importer/analysis")
                        .contentType("application/json")
                        .content(mapper.writeValueAsBytes(request()))
                        .principal(() -> "alice"))
                .andExpect(MockMvcResultMatchers.status()
                        .isNotFound());
        mvc.perform(MockMvcRequestBuilders.multipart("/importer/upload")
                        .file(new MockMultipartFile("file", "upload.csv", "text/csv", "unchanged".getBytes())))
                .andExpect(MockMvcResultMatchers.status()
                        .isCreated())
                .andExpect(MockMvcResultMatchers.content()
                        .string("upload.csv"));
        Assertions.assertEquals(
                "unchanged", Files.readString(storage.get("upload.csv").toPath()));
    }

    @Test
    @DisplayName("Test uploads are owner bound expire and cleanup")
    void testUploadsAreOwnerBoundExpireAndCleanup() throws Exception {
        MockMultipartFile source = new MockMultipartFile(
                "file",
                "data.csv",
                "text/csv",
                "ags;datum;wert\n001;2025-01-01;12,1\n".getBytes(StandardCharsets.UTF_8));
        Map<String, Object> result = sessions.analyze("alice", request(), source);
        String id = (String) result.get("analysisId");
        Source staged = (Source) result.get("source");
        String name = staged.dataSource().getParameters().get(0).getValue();
        Assertions.assertTrue(storage.getOwned(name, "alice").isFile());
        Assertions.assertFalse(storage.getOwned(name, "bob").exists());
        Assertions.assertEquals(
                404,
                Assertions.assertThrows(ResponseStatusException.class, () -> sessions.delete("bob", id))
                        .getStatusCode()
                        .value());
        clock.now = clock.now.plusSeconds(901);
        sessions.expire();
        Assertions.assertTrue(storage.getOwned(name, "alice").exists());
        Assertions.assertEquals(
                404,
                Assertions.assertThrows(ResponseStatusException.class, () -> sessions.delete("alice", id))
                        .getStatusCode()
                        .value());
    }

    @Test
    @DisplayName("Test expired release cannot be opened after restart")
    void testExpiredReleaseCannotBeOpenedAfterRestart() throws Exception {
        Map<String, Object> result = sessions.analyze(
                "alice",
                request(),
                new MockMultipartFile("file", "source.csv", "text/csv", "id;value\n001;1\n".getBytes()));
        String name = ((Source) result.get("source"))
                .dataSource()
                .getParameters()
                .get(0)
                .getValue();
        Files.setLastModifiedTime(
                storage.getOwned(name, "alice").toPath(), FileTime.fromMillis(0));
        FileStorageService restarted = new FileStorageService();
        restarted.setOwnerScopedUploads(true);
        restarted.setFileStorageLocation(directory.toString());
        restarted.afterPropertiesSet();
        Assertions.assertFalse(restarted.getOwned(name, "alice").exists());
    }

    @Test
    @DisplayName("Test web source snapshot is used by existing file retriever and converter")
    void testWebSourceSnapshotIsUsedByExistingFileRetrieverAndConverter() throws Exception {
        HttpRetriever retriever = mock(HttpRetriever.class);
        byte[] original = "ags;datum;wert\n001;2025-01-01;12,1\n".getBytes(StandardCharsets.UTF_8);
        when(retrievers.getDataSourceRetriever("HTTP")).thenReturn(Optional.of(retriever));
        when(retriever.retrieveDataset(any())).thenReturn(new Dataset<>(new ByteArrayInputStream(original)));
        Request request = request();
        request.dataSource = new DataSourceDefinitionType()
                .type(DataSourceDefinitionType.TypeEnum.HTTP)
                .parameters(List.of(new ParameterValueType().name("URL").value("https://example.invalid/source.csv")));
        Map<String, Object> result = sessions.analyze("alice", request, null);
        Source snapshot = (Source) result.get("source");
        Assertions.assertEquals(
                DataSourceDefinitionType.TypeEnum.FILE, snapshot.dataSource().getType());
        MockHttpServletRequest servletRequest = new MockHttpServletRequest();
        servletRequest.setUserPrincipal(() -> "alice");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(servletRequest));
        Dataset<File> finalSource = new FileRetriever(storage).retrieveDataset(snapshot.dataSource());
        Assertions.assertArrayEquals(
                original, Files.readAllBytes(finalSource.getData().toPath()));
        AbstractConverter converter =
                converters.getConverter(request.converter.getName()).orElseThrow();
        IndicatorPropertyMappingType mapping = new IndicatorPropertyMappingType()
                .spatialReferenceKeyProperty("ags")
                .keepMissingOrNullValueIndicator(false)
                .timeseriesMappings(List.of(new TimeseriesMappingType()
                        .indicatorValueProperty("wert")
                        .timestampProperty("datum")));
        List<IndicatorValue> values = converter.convertIndicators(request.converter, finalSource, mapping);
        Assertions.assertEquals("001", values.get(0).getSpatialReferenceKey());
        Assertions.assertEquals(
                12.1f, values.get(0).getTimeSeriesValueList().get(0).getValue());
        verify(retriever, times(1)).retrieveDataset(any());
        PreviewRequest previewRequest = new PreviewRequest();
        previewRequest.converter = request.converter;
        previewRequest.indicatorPropertyMapping = mapping;
        AnalysisModels.Preview preview = sessions.preview("alice", (String) result.get("analysisId"), previewRequest);
        JsonNode json = mapper.valueToTree(preview);
        Assertions.assertEquals(
                2, json.path("rows").get(0).path("sourcePosition").path("row").asInt());
        Assertions.assertEquals(
                2,
                json.path("rows")
                        .get(0)
                        .path("sourcePositions")
                        .get(0)
                        .path("row")
                        .asInt());
        verify(retriever, times(1)).retrieveDataset(any());
    }

    @Test
    @DisplayName("Test reanalysis owns independent snapshot and admission is bounded")
    void testReanalysisOwnsIndependentSnapshotAndAdmissionIsBounded() throws Exception {
        MockMultipartFile upload =
                new MockMultipartFile("file", "file.csv", "text/csv", "id;value\n001;1\n".getBytes());
        Map<String, Object> first = sessions.analyze("alice", request(), upload);
        Request secondRequest = request();
        secondRequest.dataSource = ((Source) first.get("source")).dataSource();
        Map<String, Object> second = sessions.analyze("alice", secondRequest, null);
        sessions.delete("alice", (String) first.get("analysisId"));
        String secondName = ((Source) second.get("source"))
                .dataSource()
                .getParameters()
                .get(0)
                .getValue();
        Assertions.assertTrue(storage.getOwned(secondName, "alice").exists());
        sessions.analyze("alice", request(), upload);
        Assertions.assertEquals(
                429,
                Assertions.assertThrows(
                                ResponseStatusException.class, () -> sessions.analyze("alice", request(), upload))
                        .getStatusCode()
                        .value());
    }

    @Test
    @DisplayName("Test controller rejects anonymous even without security filter")
    void testControllerRejectsAnonymousEvenWithoutSecurityFilter() {
        AnalysisApiController controller = new AnalysisApiController(sessions);
        Assertions.assertEquals(
                401,
                Assertions.assertThrows(ResponseStatusException.class, () -> controller.analyze(request(), null))
                        .getStatusCode()
                        .value());
    }

    @Test
    @DisplayName("Test remote spatial snapshots use existing final file path without refetch")
    void testRemoteSpatialSnapshotsUseExistingFinalFilePathWithoutRefetch() throws Exception {
        byte[] geojson =
                "{\"type\":\"FeatureCollection\",\"features\":[{\"type\":\"Feature\",\"properties\":{\"gebiet\":\"001\",\"name\":\"Nord\"},\"geometry\":{\"type\":\"Point\",\"coordinates\":[7,51]}}]}"
                        .getBytes(StandardCharsets.UTF_8);
        byte[] wfs =
                getClass().getResourceAsStream("/wfs11-response.gml").readAllBytes();
        for (String name : List.of("GeoJSON", "OGC API - Features", "WFS_v1")) {
            HttpRetriever retriever = mock(HttpRetriever.class);
            boolean isWfs = name.equals("WFS_v1");
            DataSourceDefinitionType.TypeEnum type = name.equals("OGC API - Features")
                    ? DataSourceDefinitionType.TypeEnum.OGCAPI_FEATURES
                    : DataSourceDefinitionType.TypeEnum.HTTP;
            when(retrievers.getDataSourceRetriever(type.getValue())).thenReturn(Optional.of(retriever));
            byte[] original = isWfs ? wfs : geojson;
            when(retriever.retrieveDataset(any())).thenReturn(new Dataset<>(new ByteArrayInputStream(original)));
            Request request = new Request();
            request.target = new Target("INDICATOR", "indicator", "spatial-unit");
            request.dataSource = new DataSourceDefinitionType()
                    .type(type)
                    .parameters(List.of(new ParameterValueType().name("URL").value("https://example.invalid/source")));
            request.converter = new ConverterDefinitionType()
                    .name(name)
                    .mimeType(isWfs ? "application/xml" : "application/geo+json")
                    .encoding("UTF-8")
                    .parameters(new ArrayList<>(
                            List.of(new ParameterValueType().name("CRS").value("EPSG:4326"))));
            if (isWfs) {
                request.converter.setSchema("http://schemas.opengis.net/wfs/1.1.0/wfs.xsd");
            }
            Map<String, Object> result = sessions.analyze("alice", request, null);
            Source snapshot = (Source) result.get("source");
            Assertions.assertEquals(
                    DataSourceDefinitionType.TypeEnum.FILE,
                    snapshot.dataSource().getType());
            MockHttpServletRequest servletRequest = new MockHttpServletRequest();
            servletRequest.setUserPrincipal(() -> "alice");
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(servletRequest));
            Dataset<File> finalSource = new FileRetriever(storage).retrieveDataset(snapshot.dataSource());
            Assertions.assertArrayEquals(
                    original, Files.readAllBytes(finalSource.getData().toPath()));
            SpatialResourcePropertyMappingType mapping = new SpatialResourcePropertyMappingType()
                    .identifierProperty("gebiet")
                    .nameProperty("name")
                    .keepAttributes(false)
                    .keepMissingOrNullValueAttributes(false);
            List<SpatialResource> converted = converters
                    .getConverter(name)
                    .orElseThrow()
                    .convertSpatialResources(request.converter, finalSource, mapping);
            Assertions.assertEquals(isWfs ? 6 : 1, converted.size());
            Assertions.assertTrue(converted.stream().allMatch(value -> value.getGeom() != null));
            PreviewRequest previewRequest = new PreviewRequest();
            previewRequest.converter = request.converter;
            previewRequest.spatialPropertyMapping = mapping;
            AnalysisModels.Preview preview =
                    sessions.preview("alice", (String) result.get("analysisId"), previewRequest);
            Assertions.assertEquals(converted.size(), preview.rows.size());
            verify(retriever, times(1)).retrieveDataset(any());
            sessions.delete("alice", (String) result.get("analysisId"));
            Assertions.assertTrue(finalSource.getData().exists());
        }
    }

    @Test
    @DisplayName("Test multipart controller uses documented parts and serialization")
    void testMultipartControllerUsesDocumentedPartsAndSerialization() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        new AnalysisApiController(sessions))
                .build();
        MockMultipartFile metadata = new MockMultipartFile(
                "request", "request.json", "application/json", mapper.writeValueAsBytes(request()));
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "source.csv",
                "text/csv",
                "ags;datum;wert\n001;2025-01-01;12,1\n".getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse response = mvc.perform(
                        MockMvcRequestBuilders.multipart(
                                        "/importer/analysis")
                                .file(metadata)
                                .file(file)
                                .principal(() -> "alice"))
                .andExpect(MockMvcResultMatchers.status()
                        .isCreated())
                .andReturn()
                .getResponse();
        JsonNode json = mapper.readTree(response.getContentAsString());
        Assertions.assertTrue(json.hasNonNull("analysisId"));
        Assertions.assertEquals(
                "FILE", json.path("source").path("dataSource").path("type").asText());
        Assertions.assertEquals(
                "001", json.path("sampleRows").get(0).path("values").path("ags").asText());
        Assertions.assertFalse(json.has("sourceRows"));
    }
}
