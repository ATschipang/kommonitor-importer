package org.n52.kommonitor.importer.analysis;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.n52.kommonitor.importer.io.file.FileStorageService;
import org.springframework.mock.web.MockMultipartFile;

import tools.jackson.databind.ObjectMapper;

public class PreviewDeviationTest {

    @TempDir
    Path directory;

    @Test
    @DisplayName("Test structure samples first thousand without rejecting full source")
    void testStructureSamplesFirstThousandWithoutRejectingFullSource() throws Exception {
        StringBuilder csv = new StringBuilder("id;datum;wert\n");
        for (int i = 0; i < 6000; i++) {
            csv.append(i)
                    .append(";1.2.2025;")
                    .append(i < 1000 ? "12,5" : "text")
                    .append('\n');
        }
        AnalysisModels.Document doc = new StructureAnalyzer()
                .analyze(csv.toString().getBytes(StandardCharsets.UTF_8), "text/csv", null, ";", null, null);
        Assertions.assertEquals(1000, doc.sampleRows.size());
        Assertions.assertEquals(6000, doc.structures.get(0).rowCount());
        Assertions.assertEquals("NUMBER", doc.structures.get(0).columns().get(2).type());
        Assertions.assertEquals("DATE", doc.structures.get(0).columns().get(1).type());
        Assertions.assertEquals(
                "d.M.yyyy",
                new ObjectMapper()
                        .valueToTree(doc)
                        .path("structures")
                        .get(0)
                        .path("columns")
                        .get(1)
                        .path("dateFormat")
                        .asText());
    }

    @Test
    @DisplayName("Test accepts more than two hundred columns")
    void testAcceptsMoreThanTwoHundredColumns() throws Exception {
        String header = IntStream.range(0, 210)
                .mapToObj(i -> "c" + i)
                .collect(Collectors.joining(";"));
        AnalysisModels.Document doc = new StructureAnalyzer()
                .analyze((header + "\n" + "1;".repeat(209) + "1\n").getBytes(), "text/csv", null, ";", null, null);
        Assertions.assertEquals(210, doc.structures.get(0).columns().size());
    }

    @Test
    @DisplayName("Test detect UTF-8 and Windows-1252 with examples")
    void testDetectsUtf8AndWindows1252WithExamples() throws Exception {
        for (String charset : new String[] {"UTF-8", "windows-1252"}) {
            AnalysisModels.Document doc = new StructureAnalyzer()
                    .analyze(
                            "name;wert\nMünster €;12,5\n".getBytes(Charset.forName(charset)),
                            "text/csv",
                            null,
                            null,
                            null,
                            null);
            Assertions.assertEquals("Münster €", doc.sampleRows.get(0).values().get("name"));
        }
    }

    @Test
    @DisplayName("Test upload uses original name and overwrites collision")
    void testUploadUsesOriginalNameAndOverwritesCollision() throws Exception {
        FileStorageService storage = new FileStorageService();
        storage.setOwnerScopedUploads(true);
        storage.setFileStorageLocation(directory.toString());
        storage.afterPropertiesSet();
        Assertions.assertEquals(
                "data.csv",
                storage.store(new MockMultipartFile("file", "data.csv", "text/csv", "first".getBytes()), null));
        Assertions.assertEquals(
                "data.csv",
                storage.store(new MockMultipartFile("file", "data.csv", "text/csv", "second".getBytes()), null));
        Assertions.assertEquals(
                "second", Files.readString(storage.get("data.csv").toPath()));
        Assertions.assertThrows(
                IOException.class,
                () -> storage.store(new MockMultipartFile("file", "../escape.csv", null, new byte[0]), null));
    }
}
