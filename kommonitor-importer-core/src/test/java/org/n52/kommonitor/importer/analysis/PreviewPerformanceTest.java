package org.n52.kommonitor.importer.analysis;

import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.PreviewRequest;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Reference;

import com.sun.management.OperatingSystemMXBean;

import java.io.BufferedWriter;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.n52.kommonitor.importer.converter.ConverterRepository;
import org.n52.kommonitor.importer.converter.TableConverter_indicator;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.entities.IndicatorValue;
import org.n52.kommonitor.importer.entities.TimeseriesValue;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.IndicatorPropertyMappingType;
import org.n52.kommonitor.models.ParameterValueType;
import org.n52.kommonitor.models.TimeseriesMappingType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Explicit local sampling probe. No services, network, or production instrumentation. */
public class PreviewPerformanceTest {

    private static final Logger LOG = LoggerFactory.getLogger(PreviewPerformanceTest.class);

    @TempDir
    Path directory;

    @Test
    @DisplayName("Test profile full preview and isolated existing converter")
    void testProfileFullPreviewAndIsolatedExistingConverter() throws Exception {
        Assumptions.assumeTrue(Boolean.getBoolean("preview.profile"), "Explicit profiling only");
        Path source = directory.resolve("large.csv");
        Reference reference = new Reference();
        reference.minimum = 0d;
        reference.maximum = 100d;
        reference.keys = new HashSet<>();
        try (BufferedWriter writer = Files.newBufferedWriter(source)) {
            writer.write("id;date;value\n");
            for (int i = 0; i < 200000; i++) {
                String id = String.format(Locale.ROOT, "%06d", i);
                writer.write(id + ";2025-01-01;" + i + "\n");
                reference.keys.add(id);
            }
        }
        GeometryHelper geometry = new GeometryHelper();
        geometry.afterPropertiesSet();
        ImportMonitor monitor = new ImportMonitor();
        FeatureDecoder decoder = new FeatureDecoder(geometry, monitor);
        TableConverter_indicator converter = spy(new TableConverter_indicator(decoder));
        converter.afterPropertiesSet();
        ConverterRepository repository = mock(ConverterRepository.class);
        when(repository.getConverter(converter.getName())).thenReturn(Optional.of(converter));
        AtomicReference<String> stage = new AtomicReference<>("preview");
        AtomicInteger conversionCalls = new AtomicInteger();
        AtomicLong beforeConversionMs = new AtomicLong();
        AtomicInteger convertedRows = new AtomicInteger();
        AtomicLong start = new AtomicLong();
        doAnswer(call -> {
                    conversionCalls.incrementAndGet();
                    beforeConversionMs.set(millis(start.get()));
                    stage.set("CONVERTER");
                    long conversionStart = System.nanoTime();
                    try {
                        @SuppressWarnings("unchecked")
                        List<IndicatorValue> values = (List<IndicatorValue>) call.callRealMethod();
                        assertResults(values);
                        convertedRows.set(values.size());
                        return values;
                    } finally {
                        LOG.info("PREVIEW_PROFILE converter_ms={}", millis(conversionStart));
                        stage.set("preview");
                    }
                })
                .when(converter)
                .convertIndicators(any(), any(), any());
        SourceInspector inspector = new SourceInspector(repository);
        ConverterDefinitionType definition = new ConverterDefinitionType()
                .name(converter.getName())
                .mimeType("text/csv")
                .encoding("UTF-8")
                .parameters(new ArrayList<>(
                        List.of(new ParameterValueType().name("Trennzeichen").value(";"))));
        PreviewRequest request = new PreviewRequest();
        request.converter = definition;
        request.indicatorPropertyMapping = new IndicatorPropertyMappingType()
                .spatialReferenceKeyProperty("id")
                .keepMissingOrNullValueIndicator(false)
                .timeseriesMappings(List.of(
                        new TimeseriesMappingType().timestampProperty("date").indicatorValueProperty("value")));
        Thread measured = Thread.currentThread();
        Runtime runtime = Runtime.getRuntime();
        AtomicLong peakHeapBytes = new AtomicLong();
        OperatingSystemMXBean processCpu =
                (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        long cpuStart = processCpu.getProcessCpuTime();
        Map<String, Long> stages = new ConcurrentHashMap<>(), stacks = new ConcurrentHashMap<>();
        ScheduledExecutorService sampler = Executors.newSingleThreadScheduledExecutor();
        sampler.scheduleAtFixedRate(
                () -> {
                    peakHeapBytes.accumulateAndGet(runtime.totalMemory() - runtime.freeMemory(), Math::max);
                    String current = stage.get();
                    stages.merge(current, 1L, Long::sum);
                    StackTraceElement[] frames = measured.getStackTrace();
                    String stack = current + " "
                            + Arrays.stream(frames)
                                    .limit(12)
                                    .map(StackTraceElement::toString)
                                    .reduce((a, b) -> a + " <- " + b)
                                    .orElse("empty");
                    stacks.merge(stack, 1L, Long::sum);
                },
                0,
                20,
                TimeUnit.MILLISECONDS);
        try {
            start.set(System.nanoTime());
            try (AnalysisBudget budget = new AnalysisBudget(120000)) {
                AnalysisModels.Preview preview = new PreviewService(
                                repository,
                                inspector,
                                monitor,
                                JsonMapper.builder()
                                        .findAndAddModules()
                                        .build())
                        .preview("profile", source, request, reference);
                Assertions.assertEquals(200000, preview.checkedRows);
                Assertions.assertEquals(50, preview.rows.size());
                Assertions.assertTrue(preview.truncated);
                Assertions.assertTrue(
                        preview.findings.stream().noneMatch(f -> f.severity().equals("ERROR")));
                for (AnalysisModels.PreviewRow row : preview.rows) {
                    assertResult((IndicatorValue) row.converted());
                }
                LOG.info(
                        "PREVIEW_PROFILE checked_rows={} preview_rows={} converted_rows={}"
                                + " all_converted_values_verified=true",
                        preview.checkedRows,
                        preview.rows.size(),
                        convertedRows.get());
            }
            LOG.info(
                    "PREVIEW_PROFILE preview rows=200000 bytes={} total_ms={} before_converter_ms={}"
                            + " converter_calls={} status=OK",
                    Files.size(source),
                    millis(start.get()),
                    beforeConversionMs.get(),
                    conversionCalls.get());
            Assertions.assertEquals(1, conversionCalls.get());
            stage.set("ISOLATED_CONVERTER");
            start.set(System.nanoTime());
            // Negative control: identical source and mapping without any preview inspection/checks/row storage.
            TableConverter_indicator isolated = new TableConverter_indicator(decoder);
            isolated.afterPropertiesSet();
            try (AnalysisBudget budget = new AnalysisBudget(120000);
                    InputStream input = Files.newInputStream(source)) {
                List<IndicatorValue> values =
                        isolated.convertIndicators(definition, new Dataset<>(input), request.indicatorPropertyMapping);
                assertResults(values);
                LOG.info(
                        "PREVIEW_PROFILE isolated_converter budget_ms=120000 elapsed_ms={} converted_rows={}"
                                + " all_converted_values_verified=true status=OK",
                        millis(start.get()),
                        values.size());
            }
        } finally {
            sampler.shutdownNow();
            Assertions.assertTrue(sampler.awaitTermination(5, TimeUnit.SECONDS));
            LOG.info(
                    "PREVIEW_PROFILE resources pid={} max_heap_bytes={}"
                            + " sampled_peak_used_heap_bytes={} process_cpu_ms={}",
                    ProcessHandle.current().pid(),
                    runtime.maxMemory(),
                    peakHeapBytes.get(),
                    TimeUnit.NANOSECONDS.toMillis(processCpu.getProcessCpuTime() - cpuStart));
            LOG.info("PREVIEW_PROFILE sample_period_ms=20 stage_samples={}", new TreeMap<>(stages));
            stacks.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                    .limit(8)
                    .forEach(entry ->
                            LOG.info("PREVIEW_PROFILE stack samples={} {}", entry.getValue(), entry.getKey()));
        }
    }

    private static void assertResults(List<IndicatorValue> values) {
        Assertions.assertEquals(200000, values.size());
        HashSet<String> keys = new HashSet<String>();
        for (IndicatorValue value : values) {
            Assertions.assertTrue(keys.add(value.getSpatialReferenceKey()));
            assertResult(value);
        }
    }

    private static void assertResult(IndicatorValue value) {
        int index = Integer.parseInt(value.getSpatialReferenceKey());
        Assertions.assertTrue(index >= 0 && index < 200000);
        Assertions.assertEquals(6, value.getSpatialReferenceKey().length());
        Assertions.assertEquals(1, value.getTimeSeriesValueList().size());
        TimeseriesValue<?> timeSeries = value.getTimeSeriesValueList().get(0);
        Assertions.assertEquals((float) index, timeSeries.getValue());
        Assertions.assertEquals(LocalDate.of(2025, 1, 1), timeSeries.getTimestamp());
    }

    private static long millis(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }
}
