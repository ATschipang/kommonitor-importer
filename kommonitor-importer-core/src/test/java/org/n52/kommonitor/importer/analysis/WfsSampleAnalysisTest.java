package org.n52.kommonitor.importer.analysis;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.PreviewRequest;

import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.geotools.geojson.geom.GeometryJSON;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.n52.kommonitor.importer.converter.ConverterRepository;
import org.n52.kommonitor.importer.converter.WFSv1Converter;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.entities.SpatialResource;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.ParameterValueType;
import org.n52.kommonitor.models.SpatialResourcePropertyMappingType;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

public class WfsSampleAnalysisTest {

    @Test
    @DisplayName("Test synthetic WFS response analyzes and previews without schema requests")
    void testSyntheticWfsResponseAnalyzesAndPreviewsWithoutSchemaRequests() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.start();
        try {
            GeometryHelper geometry = new GeometryHelper();
            geometry.afterPropertiesSet();
            ImportMonitor monitor = new ImportMonitor();
            WFSv1Converter converter = new WFSv1Converter(new FeatureDecoder(geometry, monitor));
            converter.afterPropertiesSet();
            ConverterRepository repository = mock(ConverterRepository.class);
            when(repository.getConverter("WFS_v1")).thenReturn(Optional.of(converter));
            SourceInspector inspector = new SourceInspector(repository);
            PreviewService previews = new PreviewService(
                    repository,
                    inspector,
                    monitor,
                    JsonMapper.builder()
                            .findAndAddModules()
                            .build());
            String raw = new String(
                    getClass()
                            .getResourceAsStream("/sample-wfs11-utm.gml")
                            .readAllBytes(),
                    StandardCharsets.UTF_8);
            String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/schema.xsd";
            // Keep the synthetic application namespace, repeated polygon properties and UTM coordinates.
            // Redirect every schema hint to a counting trap, including escaped UTF-16 input.
            String trapped = raw.replaceAll(
                    "(?s)xsi:schemaLocation=\"[^\"]*\"",
                    "xsi:schemaLocation=\"https://sample.example/planning " + endpoint
                            + "\" xsi:noNamespaceSchemaLocation=\"" + endpoint + "\"");
            ConverterDefinitionType definition = new ConverterDefinitionType()
                    .name("WFS_v1")
                    .mimeType("application/xml")
                    .encoding("UTF-8")
                    .encodingMethod(ConverterDefinitionType.EncodingMethodEnum.MANUAL)
                    .schema("http://schemas.opengis.net/wfs/1.1.0/wfs.xsd")
                    .parameters(new ArrayList<>(
                            List.of(new ParameterValueType().name("CRS").value("EPSG:25832"))));
            for (byte[] source : List.of(
                    raw.getBytes(StandardCharsets.UTF_8),
                    trapped.getBytes(StandardCharsets.UTF_8),
                    trapped.replace("UTF-8", "UTF-16").getBytes(StandardCharsets.UTF_16),
                    trapped.replace("gml:", "geo:")
                            .replace("xmlns:gml=", "xmlns:geo=")
                            .getBytes(StandardCharsets.UTF_8))) {
                try (AnalysisModels.Document doc = inspector.inspect(source, definition)) {
                    Assertions.assertEquals(3, doc.sourceRows.size());
                    Assertions.assertEquals("EPSG:25832", doc.crs);
                    Assertions.assertEquals(
                            Set.of("SP-01", "SP-02", "SP-03"),
                            new HashSet<>(doc.sampleRows.stream()
                                    .map(r -> r.values().get("planid"))
                                    .toList()));
                    Assertions.assertTrue(doc.sampleRows.stream()
                            .allMatch(r -> r.values().get("name") != null && r.geometry() != null));
                    Assertions.assertDoesNotThrow(
                            () -> new ObjectMapper().writeValueAsString(doc));
                }
                PreviewRequest request = new PreviewRequest();
                request.converter = definition;
                request.spatialPropertyMapping = new SpatialResourcePropertyMappingType()
                        .identifierProperty("planid")
                        .nameProperty("name")
                        .keepAttributes(true)
                        .keepMissingOrNullValueAttributes(false);
                AnalysisModels.Preview preview = previews.preview("sample-wfs", source, request);
                Assertions.assertEquals(3, preview.checkedRows);
                Assertions.assertEquals(3, preview.rows.size());
                Assertions.assertTrue(
                        preview.findings.stream().noneMatch(f -> f.severity().equals("ERROR")),
                        () -> preview.findings.toString());
                Assertions.assertDoesNotThrow(
                        () -> new ObjectMapper().writeValueAsString(preview));
                JsonNode json = new ObjectMapper().valueToTree(preview.featureCollection);
                Assertions.assertEquals(3, json.path("features").size());
                for (JsonNode feature : json.path("features")) {
                    Geometry shape = new GeometryJSON()
                            .read(new StringReader(
                                    feature.path("geometry").toString()));
                    Envelope bounds = shape.getEnvelopeInternal();
                    Assertions.assertTrue(
                            bounds.getMinX() > 8.99
                                    && bounds.getMaxX() < 9.01
                                    && bounds.getMinY() > 50.5
                                    && bounds.getMaxY() < 50.6,
                            "WGS84 preview must locate the synthetic UTM grid near the zone meridian: " + bounds);
                    if (feature.path("id").asText().equals("SP-03")) {
                        Assertions.assertEquals(2, shape.getNumGeometries());
                        Assertions.assertEquals(9.002823241, bounds.getMinX(), 0.00001);
                        Assertions.assertEquals(50.553730969, bounds.getMinY(), 0.00001);
                        Assertions.assertEquals(9.004658419, bounds.getMaxX(), 0.00001);
                        Assertions.assertEquals(50.554450411, bounds.getMaxY(), 0.00001);
                    }
                }
                List<SpatialResource> finalValues = converter.convertSpatialResources(
                        definition,
                        new Dataset<>(new ByteArrayInputStream(source)),
                        request.spatialPropertyMapping);
                Assertions.assertEquals(3, finalValues.size());
                Assertions.assertEquals(
                        2,
                        finalValues.stream()
                                .filter(v -> v.getId().equals("SP-03"))
                                .findFirst()
                                .orElseThrow()
                                .getGeom()
                                .getNumGeometries());
                Assertions.assertEquals(0, requests.get(), "Analysis and conversion must never fetch schema hints");
            }
            byte[] dtd = ("<!DOCTYPE x SYSTEM '" + endpoint + "'><x/>").getBytes(StandardCharsets.UTF_8);
            Assertions.assertThrows(AnalysisRejectedException.class, () -> inspector.inspect(dtd, definition));
            byte[] xxe = ("<?xml version='1.0' encoding='UTF-16'?><!DOCTYPE x [<!ENTITY external SYSTEM '" + endpoint
                            + "'>]><x>&external;</x>")
                    .getBytes(StandardCharsets.UTF_16);
            Assertions.assertThrows(AnalysisRejectedException.class, () -> inspector.inspect(xxe, definition));
            for (String instruction : List.of(
                    "<xi:include xmlns:xi='http://www.w3.org/2001/XInclude' href='" + endpoint + "'/>",
                    "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema'><xs:import schemaLocation='" + endpoint
                            + "'/></xs:schema>")) {
                byte[] included = ("<wfs:FeatureCollection xmlns:wfs='http://www.opengis.net/wfs'>" + instruction
                                + "</wfs:FeatureCollection>")
                        .getBytes(StandardCharsets.UTF_8);
                Assertions.assertThrows(AnalysisRejectedException.class, () -> inspector.inspect(included, definition));
            }
            definition
                    .getParameters()
                    .add(new ParameterValueType().name("SCHEMA_LOCATION").value(endpoint));
            Assertions.assertThrows(
                    AnalysisRejectedException.class,
                    () -> inspector.inspect(raw.getBytes(StandardCharsets.UTF_8), definition));
            Assertions.assertEquals(0, requests.get(), "DTD must be rejected before resolution");
        } finally {
            server.stop(0);
        }
    }
}
