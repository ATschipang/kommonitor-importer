package org.n52.kommonitor.importer.analysis;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.n52.kommonitor.models.AggregationType;
import org.n52.kommonitor.models.ClassificationTypeEnum;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.DataSourceDefinitionType;
import org.n52.kommonitor.models.IndicatorPropertyMappingType;
import org.n52.kommonitor.models.SpatialResourcePropertyMappingType;
import org.n52.kommonitor.models.TimeseriesMappingType;

import tools.jackson.databind.JsonNode;

/** Additive wire contract. Positions refer to the immutable source, never sorted preview rows. */
public final class AnalysisModels {

    private AnalysisModels() {}

    public record Position(String structure, long row, String featureId) {}

    public record Finding(
            String severity,
            String category,
            String code,
            String message,
            Position sourcePosition,
            String method,
            String scope,
            long count,
            String reference,
            List<Position> examples,
            String thresholdNote) {}

    public record Column(String name, String type, List<Object> examples, boolean nullable, String dateFormat) {}

    public record Structure(String name, List<Column> columns, long rowCount) {}

    public record Suggestion(String role, String column, String reason, String confidence) {}

    public record SourceRow(Position sourcePosition, Map<String, Object> values, Object geometry) {}

    public record CrsCandidate(String code, boolean fits, String reason) {}

    public static class Document implements AutoCloseable {

        public String mimeType;
        public String encoding;
        public String separator;
        public String selectedStructure;
        public List<Structure> structures = new ArrayList<>();
        public List<SourceRow> sampleRows = new ArrayList<>();
        public List<Suggestion> suggestions = new ArrayList<>();
        public List<TimeseriesMappingType> timeseriesSuggestions = new ArrayList<>();
        public List<Finding> findings = new ArrayList<>();
        public String crs;
        public String crsReason;
        public List<CrsCandidate> crsCandidates = new ArrayList<>();
        public String crsSuggestion;

        @JsonIgnore
        public String declaredCrs;

        public double[] extent;
        public Set<String> geometryTypes = new LinkedHashSet<>();
        public boolean truncated;
        // Full bounded source rows are kept inside the session, not serialized as a second sample.
        @JsonIgnore
        public List<SourceRow> sourceRows = new ArrayList<>();

        @Override
        public void close() throws IOException {
            if (sourceRows instanceof RowStore rows) {
                rows.close();
            }
        }
    }

    public record Target(String resourceType, String resourceId, String spatialUnitId) {}

    public static class Request {

        /** Optional early target binding. Omit for source-first preparation. */
        public Target target;

        public DataSourceDefinitionType dataSource;
        public ConverterDefinitionType converter;
        public String sheet;
        public String separator;
        public String encoding;
        public String crs;
    }

    public static class Checks {

        public List<String> referenceKeys;
        public Integer expectedGeometryCount;
        public Integer timeIntervalMonths;
        public Double outlierIqrFactor;
    }

    /** Read from Data Management by the service, never from JSON checks. */
    public static class Reference {

        public ClassificationTypeEnum classificationType = ClassificationTypeEnum.QUANTITATIVE;
        public Set<String> keys;
        final Map<String, Map<JsonNode, String>> geometriesByKey = new LinkedHashMap<>();
        Integer geometrySrid;
        public Map<String, Set<LocalDate>> dates = new LinkedHashMap<>();
        public Double minimum;
        public Double maximum;
        public int intervalMonths = 12;
        public double outlierTolerance = 0;
    }

    public static class PreviewRequest {

        /** Required at completion unless the analysis already bound its target. */
        public Target target;

        public ConverterDefinitionType converter;
        public IndicatorPropertyMappingType indicatorPropertyMapping;
        public SpatialResourcePropertyMappingType spatialPropertyMapping;
        public Integer limit;
        public Checks checks;
        /** Same definitions as the existing indicator update and dry-run contract. */
        public List<AggregationType> aggregations;
    }

    public record Source(DataSourceDefinitionType dataSource, String filename) {}

    public record PreviewRow(List<Position> sourcePositions, Object converted) {
        public Position getSourcePosition() {
            return sourcePositions.isEmpty() ? null : sourcePositions.get(0);
        }
    }

    public static class Preview {

        /** Existing import source, available only after an error-free final preview. */
        public Source source;

        public String analysisId;
        public String configurationFingerprint;
        public String outputCrs = "EPSG:4326";
        public List<PreviewRow> rows = new ArrayList<>();
        public Map<String, Object> featureCollection =
                new LinkedHashMap<>(Map.of("type", "FeatureCollection", "features", new ArrayList<>()));
        public List<Finding> findings = new ArrayList<>();
        public boolean truncated;
        public int checkedRows;
        public List<AggregationPreview> aggregations = new ArrayList<>();
    }

    public static class AggregationPreview {

        public Target target;
        public AggregationType.AggregateFunctionEnum aggregateFunction;
        public String spatialReferenceKeyProperty;
        public List<PreviewRow> rows = new ArrayList<>();
        public List<Finding> findings = new ArrayList<>();
        /** Source rows examined, total calculated groups and returned group limit. */
        public int checkedRows;

        public int totalRows;
        public boolean truncated;
    }

    public static Finding finding(
            String severity, String category, String code, String message, Position position, String method) {
        return new Finding(
                severity,
                category,
                code,
                message,
                position,
                method,
                Set.of("SEPARATOR_DETECTED", "SEPARATOR_AMBIGUOUS", "SHEET_SELECTION", "CRS_CONFLICT", "CRS_REQUIRED")
                                .contains(code)
                        ? "SAMPLE"
                        : "FULL",
                position == null ? 0 : 1,
                method,
                position == null ? List.of() : List.of(position),
                Set.of("KEY", "TIME_GAP", "OUTLIER", "GEOMETRY_COUNT").contains(category)
                        ? "Configured default, not binding for the domain. Confirm it explicitly before importing."
                        : null);
    }

    public static Finding domain(
            String category, String code, long count, String reference, List<Position> examples, String message) {
        return new Finding(
                count > 0 ? "WARNING" : "NOTE",
                category,
                code,
                message,
                examples.isEmpty() ? null : examples.get(0),
                reference,
                "FULL",
                count,
                reference,
                examples.stream().limit(5).toList(),
                "Configured default, not binding for the domain. Confirm it explicitly before importing.");
    }
}
