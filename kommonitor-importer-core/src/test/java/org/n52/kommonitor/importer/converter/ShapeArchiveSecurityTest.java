package org.n52.kommonitor.importer.converter;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

public class ShapeArchiveSecurityTest {

    private ShapeConverter restricted() {
        ShapeConverter converter = new ShapeConverter(null);
        ReflectionTestUtils.setField(converter, "restrictedSources", true);
        return converter;
    }

    private byte[] manyEntries() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (int i = 0; i < 101; i++) {
                zip.putNextEntry(new ZipEntry("entry" + i));
                zip.write(1);
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    @Test
    @DisplayName("Test unrestricted import keeps archives without limits")
    void testUnrestrictedImportKeepsArchivesWithoutLimits() throws Exception {
        Assertions.assertNotNull(new ShapeConverter(null).unzipFolder(new ByteArrayInputStream(manyEntries())));
    }

    @Test
    @DisplayName("Test rejects excessive entries")
    void testRejectsExcessiveEntries() throws Exception {
        byte[] bytes = manyEntries();
        Assertions.assertThrows(IOException.class, () -> restricted()
                .unzipFolder(new ByteArrayInputStream(bytes)));
    }

    @Test
    @DisplayName("Test rejects excessive expansion")
    void testRejectsExcessiveExpansion() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("large.shp"));
            zip.write(new byte[2 * 1024 * 1024]);
            zip.closeEntry();
        }
        Assertions.assertThrows(IOException.class, () -> restricted()
                .unzipFolder(new ByteArrayInputStream(bytes.toByteArray())));
    }

    @Test
    @DisplayName("Test counts directory payloads")
    void testCountsDirectoryPayloads() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("folder/"));
            zip.write(new byte[2 * 1024 * 1024]);
            zip.closeEntry();
        }
        Assertions.assertThrows(IOException.class, () -> restricted()
                .unzipFolder(new ByteArrayInputStream(bytes.toByteArray())));
    }
}
