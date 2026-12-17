package org.n52.kommonitor.importer.converter;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedList;
import java.util.List;

import org.geotools.data.simple.SimpleFeatureCollection;
import org.geotools.data.simple.SimpleFeatureIterator;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.n52.kommonitor.importer.analysis.AnalysisBudget;
import org.n52.kommonitor.importer.analysis.AnalysisRejectedException;

public class TableCsvTraversalTest {

    @Test
    @DisplayName("Test sequential rows do not require indexed data access")
    void testSequentialRowsDoNotRequireIndexedDataAccess() throws Exception {
        TableCsvTraversalTest.CountedLinkedList rows = new CountedLinkedList();
        rows.add(new String[] {"id", "value"});
        for (int i = 0; i < 1000; i++) {
            rows.add(new String[] {"id-" + i, String.valueOf(i)});
        }

        SimpleFeatureCollection features = build(rows);

        Assertions.assertEquals(1000, features.size());
        Assertions.assertEquals(1, rows.indexedReads, "Only the header may use constant-cost get(0)");
        List<List<Object>> values = attributes(features);
        Assertions.assertTrue(values.contains(List.of("id-0", "0")));
        Assertions.assertTrue(values.contains(List.of("id-999", "999")));
    }

    @Test
    @DisplayName("Test preserves header filtering empty rows and values for both list types")
    void testPreservesHeaderFilteringEmptyRowsAndValuesForBothListTypes() throws Exception {
        List<String[]> rows = Arrays.asList(
                new String[] {"id", null, "value"},
                new String[] {"first", "ignored", "quoted; value\nnext line"},
                new String[] {"", null, ""},
                new String[] {},
                new String[] {"second", "ignored", ""},
                new String[] {"third"},
                new String[] {" ", "ignored", "0"});
        List<List<Object>> expected = List.of(
                List.of("first", "quoted; value\nnext line"), List.of("second", ""),
                Arrays.asList("third", null), List.of(" ", "0"));
        for (List<String[]> input : List.of(new ArrayList<>(rows), new LinkedList<>(rows))) {
            SimpleFeatureCollection features = build(input);
            Assertions.assertEquals(
                    List.of("id", "value"),
                    features.getSchema().getAttributeDescriptors().stream()
                            .map(descriptor -> descriptor.getLocalName())
                            .toList());
            // GeoTools sorts the collection by generated feature ID, not by input row.
            List<List<Object>> actual = attributes(features);
            Assertions.assertEquals(expected.size(), actual.size());
            Assertions.assertTrue(actual.containsAll(expected));
        }
    }

    @Test
    @DisplayName("Test preserves header only and empty input behavior")
    void testPreservesHeaderOnlyAndEmptyInputBehavior() throws Exception {
        Assertions.assertTrue(build(List.<String[]>of(new String[] {"id"})).isEmpty());
        Assertions.assertThrows(IndexOutOfBoundsException.class, () -> build(new LinkedList<>()));
    }

    @Test
    @DisplayName("Test checks budget before processing every row including empty rows")
    void testChecksBudgetBeforeProcessingEveryRowIncludingEmptyRows() {
        LinkedList<String[]> rows = new LinkedList<String[]>();
        rows.add(new String[] {"id"});
        rows.add(new String[] {""});
        try (AnalysisBudget ignored = new AnalysisBudget(-1)) {
            AnalysisRejectedException rejected =
                    Assertions.assertThrows(AnalysisRejectedException.class, () -> build(rows));
            Assertions.assertEquals("ANALYSIS_TIMEOUT", rejected.getCode());
        }
    }

    private SimpleFeatureCollection build(List<String[]> rows) throws Exception {
        Method method = AbstractTableConverter.class.getDeclaredMethod("buildFeatureCollectionFromCSVRows", List.class);
        method.setAccessible(true);
        try {
            return (SimpleFeatureCollection) method.invoke(new TableConverter_indicator(null), rows);
        } catch (InvocationTargetException ex) {
            if (ex.getCause() instanceof Exception cause) {
                throw cause;
            }
            throw ex;
        }
    }

    private List<List<Object>> attributes(SimpleFeatureCollection features) {
        List<List<Object>> result = new ArrayList<>();
        try (SimpleFeatureIterator iterator = features.features()) {
            while (iterator.hasNext()) {
                result.add(iterator.next().getAttributes());
            }
        }
        return result;
    }

    private static class CountedLinkedList extends LinkedList<String[]> {

        int indexedReads;

        @Override
        public String[] get(int index) {
            indexedReads++;
            return super.get(index);
        }
    }
}
