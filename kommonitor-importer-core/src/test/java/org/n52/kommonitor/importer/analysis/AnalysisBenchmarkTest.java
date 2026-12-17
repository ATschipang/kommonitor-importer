package org.n52.kommonitor.importer.analysis;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.PreviewRequest;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Reference;

import java.io.BufferedWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.n52.kommonitor.importer.converter.AbstractConverter;
import org.n52.kommonitor.importer.converter.ConverterRepository;
import org.n52.kommonitor.importer.converter.TableConverter_indicator;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.IndicatorPropertyMappingType;
import org.n52.kommonitor.models.ParameterValueType;
import org.n52.kommonitor.models.TimeseriesMappingType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.databind.json.JsonMapper;

/** Explicit benchmark with synthetic data. No remote source is contacted. */
public class AnalysisBenchmarkTest {

    private static final Logger LOG = LoggerFactory.getLogger(AnalysisBenchmarkTest.class);

    @TempDir
    Path directory;

    @Test
    @DisplayName("Test measure two hundred thousand rows")
    void testMeasureTwoHundredThousandRows() throws Exception {
        Assumptions.assumeTrue(Boolean.getBoolean("preview.benchmark"), "Explicit benchmark only");
        GeometryHelper geometry = new GeometryHelper();
        geometry.afterPropertiesSet();
        ImportMonitor monitor = new ImportMonitor();
        FeatureDecoder decoder = new FeatureDecoder(geometry, monitor);
        ConverterRepository repository = mock(ConverterRepository.class);
        AbstractConverter converter = new TableConverter_indicator(decoder);
        converter.afterPropertiesSet();
        when(repository.getConverter(converter.getName())).thenReturn(Optional.of(converter));
        SourceInspector inspector = new SourceInspector(repository);
        Path large = directory.resolve("large.csv");
        try (BufferedWriter writer = Files.newBufferedWriter(large)) {
            writer.write("id;date;value\n");
            for (int i = 0; i < 200000; i++) {
                writer.write(String.format(Locale.ROOT, "%06d;2025-01-01;%d\n", i, i));
            }
        }
        ConverterDefinitionType definition = definition();
        long start = System.nanoTime();
        try (AnalysisBudget budget = new AnalysisBudget(120000);
                AnalysisModels.Document doc = inspector.inspect(large, definition)) {
            Assertions.assertEquals(200000, doc.structures.get(0).rowCount());
            Assertions.assertEquals(1000, doc.sampleRows.size());
        }
        LOG.info(
                "PREVIEW_BENCH analysis synthetic-200000.csv bytes={} ms={} status=OK",
                Files.size(large),
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        definition
                .getParameters()
                .add(new ParameterValueType().name("Trennzeichen").value(";"));
        PreviewRequest request = new PreviewRequest();
        request.converter = definition;
        request.indicatorPropertyMapping = new IndicatorPropertyMappingType()
                .spatialReferenceKeyProperty("id")
                .keepMissingOrNullValueIndicator(false)
                .timeseriesMappings(List.of(
                        new TimeseriesMappingType().timestampProperty("date").indicatorValueProperty("value")));
        Reference reference = new Reference();
        reference.minimum = 0d;
        reference.maximum = 100d;
        reference.keys = new HashSet<>();
        for (int i = 0; i < 200000; i++) {
            reference.keys.add(String.format(Locale.ROOT, "%06d", i));
        }
        start = System.nanoTime();
        String previewStatus = "OK";
        try (AnalysisBudget budget = new AnalysisBudget(Long.getLong("preview.budget-ms", 120000L))) {
            AnalysisModels.Preview preview = new PreviewService(
                            repository,
                            inspector,
                            monitor,
                            JsonMapper.builder()
                                    .findAndAddModules()
                                    .build())
                    .preview("benchmark", large, request, reference);
            Assertions.assertEquals(200000, preview.checkedRows);
            Assertions.assertEquals(50, preview.rows.size());
            Assertions.assertEquals(
                    199899,
                    preview.findings.stream()
                            .filter(f -> f.code().equals("OUTLIER"))
                            .findFirst()
                            .orElseThrow()
                            .count());
        } catch (AnalysisRejectedException timeout) {
            Assertions.assertEquals("ANALYSIS_TIMEOUT", timeout.getCode());
            previewStatus = timeout.getCode();
        }
        LOG.info(
                "PREVIEW_BENCH preview synthetic-200000.csv bytes={} ms={} status={}",
                Files.size(large),
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start),
                previewStatus);
    }

    private ConverterDefinitionType definition() {
        return new ConverterDefinitionType()
                .name("Tabelle_Zeitreihe_zu_Indikator")
                .mimeType("text/csv")
                .encoding("UTF-8")
                .parameters(new ArrayList<>());
    }
}
