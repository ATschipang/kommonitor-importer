package org.n52.kommonitor.importer.converter;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.n52.kommonitor.importer.analysis.AnalysisBudget;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.ParameterValueType;
import org.n52.kommonitor.models.SpatialResourcePropertyMappingType;

public class ShapeArchivePolicyTest {

    @Test
    @DisplayName("Test archive above 20 MiB works with and without analysis budget")
    void testArchiveAbove20MiBWorksWithAndWithoutAnalysisBudget() throws Exception {
        GeometryHelper geometry = new GeometryHelper();
        geometry.afterPropertiesSet();
        ShapeConverter converter = new ShapeConverter(new FeatureDecoder(geometry, new ImportMonitor()));
        converter.afterPropertiesSet();
        byte[] bytes = archive();
        ConverterDefinitionType def = new ConverterDefinitionType()
                .name(converter.getName())
                .mimeType("application/zip")
                .parameters(List.of(new ParameterValueType().name("CRS").value("EPSG:25832")));
        SpatialResourcePropertyMappingType mapping = new SpatialResourcePropertyMappingType()
                .identifierProperty("gebiet")
                .nameProperty("name")
                .keepAttributes(false)
                .keepMissingOrNullValueAttributes(false);
        try (AnalysisBudget budget = new AnalysisBudget(30000)) {
            Assertions.assertEquals(
                    6,
                    converter
                            .inspectSource(def, new Dataset<>(new ByteArrayInputStream(bytes)))
                            .size());
            Assertions.assertEquals(
                    6,
                    converter
                            .convertSpatialResources(def, new Dataset<>(new ByteArrayInputStream(bytes)), mapping)
                            .size());
        }
        Assertions.assertEquals(
                6,
                converter
                        .convertSpatialResources(def, new Dataset<>(new ByteArrayInputStream(bytes)), mapping)
                        .size());
    }

    private byte[] archive() throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output);
                ZipInputStream input =
                        new ZipInputStream(getClass().getResourceAsStream("/shape-utm32.zip"))) {
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                zip.putNextEntry(new ZipEntry(entry.getName()));
                input.transferTo(zip);
                zip.closeEntry();
            }
            // Incompressible padding crosses 20 MiB without approaching the expansion ratio.
            zip.setLevel(0);
            zip.putNextEntry(new ZipEntry("padding.bin"));
            byte[] block = new byte[1024 * 1024];
            new Random(42).nextBytes(block);
            for (int i = 0; i < 21; i++) {
                zip.write(block);
            }
            zip.closeEntry();
        }
        return output.toByteArray();
    }
}
