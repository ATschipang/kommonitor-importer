package org.n52.kommonitor.importer.analysis;

import static org.n52.kommonitor.importer.analysis.AnalysisModels.Document;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Position;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.SourceRow;

import java.util.Iterator;
import java.util.Map;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

public class RowStoreTest {

    @Test
    @DisplayName("Test closing document stops an unfinished disk traversal")
    void testClosingDocumentStopsAnUnfinishedDiskTraversal() throws Exception {
        Document document = new Document();
        document.sourceRows = new RowStore();
        document.sourceRows.add(new SourceRow(new Position("table", 2, null), Map.of("id", "001"), null));
        document.sourceRows.add(new SourceRow(new Position("table", 3, null), Map.of("id", "002"), null));
        Iterator<SourceRow> rows = document.sourceRows.iterator();
        Assertions.assertEquals("001", rows.next().values().get("id"));
        document.close();
        Assertions.assertThrows(IllegalStateException.class, rows::next);
        Assertions.assertDoesNotThrow(document::close);
    }
}
