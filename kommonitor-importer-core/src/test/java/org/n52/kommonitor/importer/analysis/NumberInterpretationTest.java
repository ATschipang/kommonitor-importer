package org.n52.kommonitor.importer.analysis;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

public class NumberInterpretationTest {

    @Test
    @DisplayName("Test decimal comma matches existing import decoder")
    void testDecimalCommaMatchesExistingImportDecoder() {
        Assertions.assertTrue(StructureAnalyzer.number("12,1"));
        Assertions.assertFalse(StructureAnalyzer.number("1.234,56"));
    }
}
