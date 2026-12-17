package org.n52.kommonitor.importer.converter;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

public class WfsPolygonPropertiesTest {

    @Test
    @DisplayName("Test combine repeated polygons before passing them to GeoTools")
    void testRepeatedPolygonsAreCombinedBeforeGeoTools() throws Exception {
        try (InputStream input = getClass().getResourceAsStream("/sample-wfs11-utm.gml")) {
            byte[] bytes = WfsPolygonProperties.normalize(input, "UTF-8", true).readAllBytes();
            Files.write(Path.of("target/sample-normalized.gml"), bytes);
            String xml = new String(bytes, StandardCharsets.UTF_8);
            Assertions.assertEquals(4, xml.split("<gml:polygonMember>", -1).length - 1);
        }
    }
}
