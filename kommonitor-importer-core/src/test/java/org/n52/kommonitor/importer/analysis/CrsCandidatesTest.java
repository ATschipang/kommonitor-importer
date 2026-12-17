package org.n52.kommonitor.importer.analysis;

import static org.n52.kommonitor.importer.analysis.AnalysisModels.CrsCandidate;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Document;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

public class CrsCandidatesTest {

    @Test
    @DisplayName("Test missing reference returns fixed list without suggestion or automatic CRS")
    void testMissingReferenceReturnsFixedListWithoutSuggestionOrAutomaticCrs() {
        Document doc = new Document();
        doc.extent = new double[] {7, 51, 8, 52};
        CrsCandidates.evaluate(doc, null);
        Assertions.assertEquals(5, doc.crsCandidates.size());
        Assertions.assertTrue(doc.crsCandidates.stream().noneMatch(CrsCandidate::fits));
        Assertions.assertNull(doc.crsSuggestion);
        Assertions.assertNull(doc.crs);
        Assertions.assertTrue(doc.findings.stream()
                .anyMatch(f -> f.code().equals("CRS_CANDIDATE")
                        && f.severity().equals("DECISION")
                        && f.scope().equals("FULL")));
    }

    @Test
    @DisplayName("Test matching PRJ needs no replacement proposal")
    void testMatchingPrjNeedsNoReplacementProposal() {
        Document doc = new Document();
        doc.extent = new double[] {7, 51, 8, 52};
        doc.declaredCrs = "EPSG:4326";
        doc.crs = "EPSG:4326";
        CrsCandidates.evaluate(doc, new double[] {6, 50, 9, 53});
        Assertions.assertTrue(doc.crsCandidates.isEmpty());
        Assertions.assertNull(doc.crsSuggestion);
        Assertions.assertTrue(doc.findings.isEmpty());
        Assertions.assertEquals("EPSG:4326", doc.crs);
    }

    @Test
    @DisplayName("Test missing coordinates and non finite coordinates never produce suggestion")
    void testMissingCoordinatesAndNonFiniteCoordinatesNeverProduceSuggestion() {
        for (double[] extent : new double[][] {null, new double[] {Double.NaN, 51, 8, 52}}) {
            Document doc = new Document();
            doc.extent = extent;
            CrsCandidates.evaluate(doc, new double[] {6, 50, 9, 53});
            Assertions.assertEquals(5, doc.crsCandidates.size());
            Assertions.assertNull(doc.crsSuggestion);
            Assertions.assertTrue(doc.crsCandidates.stream().noneMatch(CrsCandidate::fits));
        }
    }
}
