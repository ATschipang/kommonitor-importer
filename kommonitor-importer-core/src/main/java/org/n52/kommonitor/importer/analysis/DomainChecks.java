package org.n52.kommonitor.importer.analysis;

import static org.n52.kommonitor.importer.analysis.AnalysisModels.Checks;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Document;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Finding;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Position;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.PreviewRequest;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Reference;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.SourceRow;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.domain;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.finding;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.n52.kommonitor.importer.converter.AbstractConverter;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.IndicatorValue;
import org.n52.kommonitor.importer.entities.TimeseriesValue;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.IndicatorPropertyMappingType;
import org.n52.kommonitor.models.ParameterValueType;
import org.n52.kommonitor.models.TimeseriesMappingType;

/** Full-file advisory checks against server-read Data Management references. */
public final class DomainChecks {

    private DomainChecks() {}
    /** Evaluate actual aggregate output, not unaggregated input values, against each target's references. */
    public static void evaluateIndicators(
            List<IndicatorValue> values,
            Map<String, List<Position>> positions,
            Reference reference,
            List<Finding> findings) {
        PreviewRequest request = new PreviewRequest();
        request.converter = new ConverterDefinitionType()
                .parameters(List.of(new ParameterValueType()
                        .name(AbstractConverter.PARAM_DATE_FORMAT)
                        .value("yyyy-MM-dd")));
        request.indicatorPropertyMapping = new IndicatorPropertyMappingType()
                .spatialReferenceKeyProperty("key")
                .timeseriesMappings(List.of(new TimeseriesMappingType()
                        .indicatorValueProperty("value")
                        .timestampProperty("date")));
        Document doc = new Document();
        for (IndicatorValue value : values) {
            for (TimeseriesValue<?> point : value.getTimeSeriesValueList()) {
                AnalysisBudget.check();
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("key", value.getSpatialReferenceKey());
                row.put("date", point.getTimestamp().toString());
                row.put("value", point.getValue());
                Position position = positions.getOrDefault(value.getSpatialReferenceKey(), List.of()).stream()
                        .findFirst()
                        .orElse(null);
                doc.sourceRows.add(new SourceRow(position, row, null));
            }
        }
        evaluate(doc, request, reference, findings);
    }

    public static void evaluate(Document doc, PreviewRequest request, List<Finding> findings) {
        evaluate(doc, request, new Reference(), findings);
    }

    public static void evaluate(Document doc, PreviewRequest request, Reference reference, List<Finding> findings) {
        String key = request.indicatorPropertyMapping != null
                ? request.indicatorPropertyMapping.getSpatialReferenceKeyProperty()
                : request.spatialPropertyMapping.getIdentifierProperty();
        long unknown = 0, known = 0;
        List<Position> examples = new ArrayList<>();
        if (reference.keys == null) {
            findings.add(unchecked("KEY", "No feature IDs available for an existing target spatial unit."));
        } else {
            for (SourceRow row : doc.sourceRows) {
                Object raw = row.values().get(key);
                if (raw != null && reference.keys.contains(raw.toString())) {
                    known++;
                } else {
                    unknown++;
                    example(examples, row.sourcePosition());
                }
            }
            findings.add(domain(
                    "KEY",
                    unknown == 0 ? "CHECKED_OK" : "UNKNOWN_KEY",
                    unknown,
                    "Target spatial unit feature IDs from Data Management",
                    examples,
                    "Unknown area keys: " + unknown + ". Matched source records: " + known + "."));
            if (known == 0) {
                findings.add(finding(
                        "ERROR",
                        "VALIDATION",
                        "NO_ASSIGNABLE_KEY",
                        "No area keys match the target spatial unit.",
                        null,
                        "Existing import rejects datasets with no matching records"));
            }
        }
        if (request.indicatorPropertyMapping == null
                || request.indicatorPropertyMapping.getTimeseriesMappings() == null) {
            findings.add(unchecked("TIME_GAP", "No time series mapping configured."));
            findings.add(unchecked("OUTLIER", "No numeric value mapping configured."));
            return;
        }
        String format = SourceInspector.parameter(request.converter, AbstractConverter.PARAM_DATE_FORMAT);
        Map<String, TreeMap<LocalDate, Position>> dates = new LinkedHashMap<>();
        long outliers = 0, invalidDates = 0, duplicates = 0;
        List<Position> outlierExamples = new ArrayList<>(),
                dateExamples = new ArrayList<>(),
                duplicateExamples = new ArrayList<>();
        for (SourceRow row : doc.sourceRows) {
            String id = String.valueOf(row.values().get(key));
            for (TimeseriesMappingType mapping : request.indicatorPropertyMapping.getTimeseriesMappings()) {
                String property = mapping.getTimestampProperty();
                LocalDate date = null;
                try {
                    date = property == null || property.isEmpty()
                            ? mapping.getTimestamp()
                            : FeatureDecoder.parsePropertyValueAsDate(
                                    row.values().get(property), format);
                } catch (Exception invalid) {
                    /* The converter reports its own failed records as well. */
                }
                if (date == null) {
                    invalidDates++;
                    example(dateExamples, row.sourcePosition());
                } else if (dates.computeIfAbsent(id, k -> new TreeMap<>()).putIfAbsent(date, row.sourcePosition())
                        != null) {
                    duplicates++;
                    example(duplicateExamples, row.sourcePosition());
                }
                Object raw = row.values().get(mapping.getIndicatorValueProperty());
                if (reference.minimum != null
                        && reference.maximum != null
                        && raw != null
                        && StructureAnalyzer.number(raw.toString())) {
                    double value = FeatureDecoder.parsePropertyValueAsFloat(raw);
                    if (value < reference.minimum - reference.outlierTolerance
                            || value > reference.maximum + reference.outlierTolerance) {
                        outliers++;
                        example(outlierExamples, row.sourcePosition());
                    }
                }
            }
        }
        if (invalidDates > 0) {
            findings.add(domain(
                    "TIME_GAP",
                    "INVALID_DATE",
                    invalidDates,
                    "Date format confirmed for FeatureDecoder",
                    dateExamples,
                    "Some time values are invalid."));
        }
        if (duplicates > 0) {
            findings.add(domain(
                    "TIME_GAP",
                    "DUPLICATE_KEY_TIME",
                    duplicates,
                    "Exact key and date comparison",
                    duplicateExamples,
                    "A key and date combination appears more than once."));
        }
        if (reference.minimum == null || reference.maximum == null) {
            findings.add(unchecked(
                    "OUTLIER", "No existing numeric values for the target indicator on the target spatial unit."));
        } else {
            findings.add(domain(
                    "OUTLIER",
                    outliers == 0 ? "CHECKED_OK" : "OUTLIER",
                    outliers,
                    "Existing value range [" + reference.minimum + ", " + reference.maximum + "], tolerance "
                            + reference.outlierTolerance,
                    outlierExamples,
                    "Values outside the existing range: " + outliers + "."));
        }
        if (reference.dates.isEmpty()) {
            findings.add(
                    unchecked("TIME_GAP", "No existing time series for the target indicator on the target spatial unit."));
            return;
        }
        long gaps = 0;
        List<Position> gapExamples = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>(reference.dates.keySet());
        ids.addAll(dates.keySet());
        for (String id : ids) {
            TreeMap<LocalDate, Position> source = dates.getOrDefault(id, new TreeMap<>());
            Set<LocalDate> existing = reference.dates.getOrDefault(id, Set.of());
            for (LocalDate date : existing) {
                if (!source.containsKey(date)) {
                    gaps++;
                    if (!source.isEmpty()) {
                        example(gapExamples, source.firstEntry().getValue());
                    }
                }
            }
            TreeSet<LocalDate> combined = new TreeSet<>(existing);
            combined.addAll(source.keySet());
            LocalDate prior = null;
            for (LocalDate date : combined) {
                AnalysisBudget.check();
                if (prior != null) {
                    LocalDate expected = prior.plusMonths(reference.intervalMonths);
                    while (expected.isBefore(date)) {
                        gaps++;
                        if (!source.isEmpty()) {
                            example(
                                    gapExamples,
                                    source.ceilingEntry(date) == null
                                            ? source.lastEntry().getValue()
                                            : source.ceilingEntry(date).getValue());
                        }
                        expected = expected.plusMonths(reference.intervalMonths);
                        AnalysisBudget.check();
                    }
                }
                prior = date;
            }
        }
        findings.add(domain(
                "TIME_GAP",
                gaps == 0 ? "CHECKED_OK" : "TIME_GAP",
                gaps,
                "Existing time series per feature ID from Data Management, interval " + reference.intervalMonths + " months",
                gapExamples,
                "Missing dates from the existing series and additional gaps in the combined series: " + gaps + "."));
    }

    public static void geometryCount(Integer actual, Checks checks, List<Finding> findings) {
        if (actual == null || checks == null || checks.expectedGeometryCount == null) {
            findings.add(unchecked("GEOMETRY_COUNT", "Expected count or spatial conversion is missing."));
            return;
        }
        if (checks.expectedGeometryCount < 0) {
            throw new AnalysisRejectedException("The expected geometry count cannot be negative.");
        }
        long difference = Math.abs((long) actual - checks.expectedGeometryCount);
        findings.add(domain(
                "GEOMETRY_COUNT",
                difference == 0 ? "CHECKED_OK" : "COUNT_MISMATCH",
                difference,
                "Confirmed expected geometry count: " + checks.expectedGeometryCount,
                List.of(),
                "Non-empty converted geometries: " + actual + "."));
    }

    private static Finding unchecked(String category, String message) {
        return domain(category, "NOT_CHECKABLE", 0, "Insufficient existing data or missing expected value", List.of(), message);
    }

    private static void example(List<Position> examples, Position position) {
        if (examples.size() < 5 && !examples.contains(position)) {
            examples.add(position);
        }
    }
}
