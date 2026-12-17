package org.n52.kommonitor.importer.analysis;

import static org.n52.kommonitor.importer.analysis.AnalysisModels.AggregationPreview;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Document;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Finding;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Position;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Preview;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.PreviewRequest;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.PreviewRow;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Reference;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.SourceRow;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Target;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.finding;

import java.io.InputStream;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.geotools.geojson.geom.GeometryJSON;
import org.locationtech.jts.geom.Envelope;
import org.n52.kommonitor.importer.calculator.IndicatorCalculator;
import org.n52.kommonitor.importer.converter.AbstractConverter;
import org.n52.kommonitor.importer.converter.ConverterRepository;
import org.n52.kommonitor.importer.converter.TableConverter_address_street_housenumber_city;
import org.n52.kommonitor.importer.converter.TableConverter_address_string;
import org.n52.kommonitor.importer.converter.TableConverter_address_structured;
import org.n52.kommonitor.importer.decoder.DecoderConfig;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.entities.IndicatorValue;
import org.n52.kommonitor.importer.entities.SpatialResource;
import org.n52.kommonitor.importer.entities.TimeseriesValue;
import org.n52.kommonitor.importer.exceptions.ImportParameterException;
import org.n52.kommonitor.importer.utils.EntityValidator;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.AggregationType;
import org.n52.kommonitor.models.ClassificationTypeEnum;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;

/** Runs the existing conversion only. Deliberately has no request handler or data-management writer. */
@Component
public class PreviewService {

    private final ConverterRepository converters;
    private final SourceInspector inspector;
    private final ImportMonitor monitor;
    private final ObjectMapper mapper;
    private final DecoderConfig decoderConfig;
    private final EntityValidator validator = new EntityValidator();

    public PreviewService(
            ConverterRepository converters, SourceInspector inspector, ImportMonitor monitor, ObjectMapper mapper) {
        this(converters, inspector, monitor, mapper, new DecoderConfig());
    }

    @Autowired
    public PreviewService(
            ConverterRepository converters,
            SourceInspector inspector,
            ImportMonitor monitor,
            ObjectMapper mapper,
            DecoderConfig decoderConfig) {
        this.converters = converters;
        this.inspector = inspector;
        this.monitor = monitor;
        this.mapper = mapper;
        this.decoderConfig = decoderConfig;
    }

    public Preview preview(String analysisId, byte[] source, PreviewRequest request) throws Exception {
        return preview(analysisId, source, request, new Reference());
    }

    public Preview preview(String analysisId, byte[] source, PreviewRequest request, Reference reference)
            throws Exception {
        Path path = Files.createTempFile("analysis-preview-", ".source");
        try {
            Files.write(path, source);
            return preview(analysisId, path, request, reference);
        } finally {
            Files.deleteIfExists(path);
        }
    }

    public Preview preview(String analysisId, Path source, PreviewRequest request, Reference reference)
            throws Exception {
        return preview(analysisId, source, request, reference, null, false);
    }

    /** Source-first completion evaluates target-dependent CRS plausibility only now. */
    public Preview preview(
            String analysisId,
            Path source,
            PreviewRequest request,
            Reference reference,
            double[] targetExtent)
            throws Exception {
        return preview(analysisId, source, request, reference, targetExtent, true, Map.of());
    }

    private Preview preview(
            String analysisId,
            Path source,
            PreviewRequest request,
            Reference reference,
            double[] targetExtent,
            boolean checkTargetCrs)
            throws Exception {
        return preview(analysisId, source, request, reference, targetExtent, checkTargetCrs, Map.of());
    }

    /** All references are read by the existing access layer before invoking conversion. */
    public Preview preview(
            String analysisId,
            Path source,
            PreviewRequest request,
            Reference reference,
            double[] targetExtent,
            boolean checkTargetCrs,
            Map<String, Reference> aggregationReferences)
            throws Exception {
        return preview(
                analysisId,
                source,
                request,
                reference,
                targetExtent,
                checkTargetCrs,
                aggregationReferences,
                aggregationTargets(request, name -> {
                    throw new AnalysisRejectedException("Resolved aggregation targets required.");
                }));
    }

    /** Resolved targets are server-only context; original name-based import bodies remain intact. */
    public Preview preview(
            String analysisId,
            Path source,
            PreviewRequest request,
            Reference reference,
            double[] targetExtent,
            boolean checkTargetCrs,
            Map<String, Reference> aggregationReferences,
            List<Target> aggregationTargets)
            throws Exception {
        if (request.converter == null
                || (request.indicatorPropertyMapping == null) == (request.spatialPropertyMapping == null)) {
            throw new AnalysisRejectedException("Exactly one mapping and one converter are required.");
        }
        if (aggregationTargets.size() != (request.aggregations == null ? 0 : request.aggregations.size())) {
            throw new AnalysisRejectedException("Aggregation target resolution is incomplete.");
        }
        int limit = request.limit == null ? 50 : request.limit;
        if (limit < 1 || limit > 100) {
            throw new AnalysisRejectedException("Preview limit must be between 1 and 100.");
        }
        ConverterDefinitionType definition =
                mapper.readValue(mapper.writeValueAsBytes(request.converter), ConverterDefinitionType.class);
        if (definition.getParameters() == null) {
            definition.setParameters(new ArrayList<>());
        }
        AbstractConverter converter = converters
                .getConverter(definition.getName())
                .orElseThrow(() -> new AnalysisRejectedException("Unknown converter."));
        converter.validateDefinition(definition);
        decoderConfig.setClassificationType(reference.classificationType);
        if (reference.classificationType == ClassificationTypeEnum.QUALITATIVE && !aggregationTargets.isEmpty()) {
            throw new AnalysisRejectedException("Qualitative indicators do not support numeric aggregation.");
        }
        try (Document doc = inspector.inspect(source, definition)) {
            if (checkTargetCrs && "application/zip".equals(definition.getMimeType())) {
                CrsCandidates.evaluate(doc, targetExtent);
            }
            Preview result = new Preview();
            result.analysisId = analysisId;
            result.checkedRows = doc.sourceRows.size();
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = Files.newInputStream(source)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    AnalysisBudget.check();
                    digest.update(buffer, 0, count);
                }
            }
            digest.update(mapper.writeValueAsBytes(request));
            if (!aggregationTargets.isEmpty()) {
                digest.update(mapper.writeValueAsBytes(aggregationTargets));
            }
            result.configurationFingerprint = HexFormat.of().formatHex(digest.digest());
            result.findings.addAll(doc.findings);
            String key = request.indicatorPropertyMapping != null
                    ? request.indicatorPropertyMapping.getSpatialReferenceKeyProperty()
                    : request.spatialPropertyMapping.getIdentifierProperty();
            validateAggregationSource(doc, request, result);
            DomainChecks.evaluate(doc, request, reference, result.findings);
            if (key == null || key.isBlank()) {
                result.findings.add(finding(
                        "ERROR",
                        "FORMAT",
                        "MAPPING_REQUIRED",
                        "A reproducible preview requires an explicit key column.",
                        null,
                        "Mapping validation"));
                DomainChecks.geometryCount(null, request.checks, result.findings);
                return result;
            }
            for (SourceRow row : doc.sourceRows) {
                if (!row.values().containsKey(key)
                        || row.values().get(key) == null
                        || row.values().get(key).toString().isBlank()) {
                    result.findings.add(finding(
                            "WARNING",
                            "VALIDATION",
                            "KEY_MISSING",
                            "Area key is missing.",
                            row.sourcePosition(),
                            "Explicit key mapping"));
                }
            }
            if (result.findings.stream().anyMatch(f -> f.severity().equals("ERROR"))) {
                DomainChecks.geometryCount(null, request.checks, result.findings);
                return result;
            }
            if (request.spatialPropertyMapping != null
                    && (converter instanceof TableConverter_address_string
                            || converter instanceof TableConverter_address_structured
                            || converter instanceof TableConverter_address_street_housenumber_city)) {
                result.findings.add(finding(
                        "NOTE",
                        "CONVERSION",
                        "GEOCODING_SKIPPED",
                        "Address preview omits geocoding. The existing final import determines the geometry.",
                        null,
                        "Tabular source preview without running the address converter"));
                try (Stream<SourceRow> rows = doc.sourceRows.stream()) {
                    rows.limit(limit).forEach(row -> {
                        Map<String, Object> values = new LinkedHashMap<>(row.values());
                        values.put("geometry", null);
                        result.rows.add(new PreviewRow(List.of(row.sourcePosition()), values));
                    });
                }
                DomainChecks.geometryCount(null, request.checks, result.findings);
                result.truncated = doc.sourceRows.size() > limit;
                return result;
            }
            Map<String, List<Position>> positions = new LinkedHashMap<>();
            for (SourceRow row : doc.sourceRows) {
                positions
                        .computeIfAbsent(String.valueOf(row.values().get(key)), k -> new ArrayList<>())
                        .add(row.sourcePosition());
            }
            int total;
            Set<String> validIndicatorKeys = new LinkedHashSet<>();
            try (InputStream input = Files.newInputStream(source)) {
                Dataset<InputStream> dataset = new Dataset<>(input);
                if (request.indicatorPropertyMapping != null) {
                    if (request.indicatorPropertyMapping.getTimeseriesMappings() == null
                            || request.indicatorPropertyMapping
                                    .getTimeseriesMappings()
                                    .isEmpty()) {
                        throw new AnalysisRejectedException("At least one time series mapping is required.");
                    }
                    List<IndicatorValue> values = aggregationTargets.isEmpty()
                            ? converter.convertIndicators(definition, dataset, request.indicatorPropertyMapping)
                            : converter.convertIndicators(
                                    definition, dataset, request.indicatorPropertyMapping, request.aggregations);
                    total = values.size();
                    boolean keepMissing =
                            Boolean.TRUE.equals(request.indicatorPropertyMapping.getKeepMissingOrNullValueIndicator());
                    Set<LocalDate> importDates = new TreeSet<>();
                    for (IndicatorValue value : values) {
                        AnalysisBudget.check();
                        if (validator.isValid(value, keepMissing)) {
                            validIndicatorKeys.add(value.getSpatialReferenceKey());
                            value.getTimeSeriesValueList().stream()
                                    .map(TimeseriesValue::getTimestamp)
                                    .filter(Objects::nonNull)
                                    .forEach(importDates::add);
                        } else {
                            finalValidationFailure(result, positions, value.getSpatialReferenceKey());
                        }
                    }
                    if (importDates.size() > 1) {
                        String dates =
                                importDates.stream().map(LocalDate::toString).collect(Collectors.joining(", "));
                        String method = "Full trial conversion before limiting preview rows";
                        result.findings.add(new Finding(
                                "NOTE",
                                "CONVERSION",
                                "IMPORT_DATES",
                                "Reference dates in valid converted records: " + dates,
                                null,
                                method,
                                "FULL",
                                importDates.size(),
                                null,
                                List.of(),
                                null));
                    }
                    if (validIndicatorKeys.isEmpty()) {
                        result.findings.add(finding(
                                "ERROR",
                                "FORMAT",
                                "NO_VALID_RECORD",
                                "No valid records remain for the existing import.",
                                null,
                                "Existing import rejects datasets with no valid records"));
                    }
                    DomainChecks.geometryCount(null, request.checks, result.findings);
                    for (IndicatorValue value : values.stream().limit(limit).toList()) {
                        result.rows.add(new PreviewRow(
                                positions.getOrDefault(value.getSpatialReferenceKey(), List.of()), value));
                    }
                    if (!aggregationTargets.isEmpty()) {
                        aggregate(doc, request, result, values, limit, aggregationTargets, aggregationReferences);
                    }
                } else {
                    List<SpatialResource> values =
                            converter.convertSpatialResources(definition, dataset, request.spatialPropertyMapping);
                    total = values.size();
                    for (SpatialResource value : values) {
                        if (!validator.isValid(value)) {
                            finalValidationFailure(result, positions, value.getId());
                        }
                    }
                    if (values.stream().noneMatch(validator::isValid)) {
                        result.findings.add(finding(
                                "ERROR",
                                "FORMAT",
                                "NO_VALID_RECORD",
                                "No valid records remain for the existing import.",
                                null,
                                "Existing import rejects datasets with no valid records"));
                    }
                    DomainChecks.geometryCount(
                            (int) values.stream()
                                    .filter(v ->
                                            v.getGeom() != null && !v.getGeom().isEmpty())
                                    .count(),
                            request.checks,
                            result.findings);
                    for (SpatialResource resource : values) {
                        if (resource.getGeom() != null) {
                            Position position = positions.getOrDefault(resource.getId(), List.of()).stream()
                                    .findFirst()
                                    .orElse(null);
                            if (!resource.getGeom().isValid()) {
                                result.findings.add(finding(
                                        "WARNING",
                                        "GEOMETRY_COUNT",
                                        "INVALID_CONVERTED_GEOMETRY",
                                        "Converted geometry is invalid.",
                                        position,
                                        "JTS Geometry.isValid on the full trial conversion within analysis limits"));
                            }
                            Envelope bounds = resource.getGeom().getEnvelopeInternal();
                            if (!bounds.isNull()
                                    && (bounds.getMinX() < -180
                                            || bounds.getMaxX() > 180
                                            || bounds.getMinY() < -90
                                            || bounds.getMaxY() > 90)) {
                                result.findings.add(finding(
                                        "DECISION",
                                        "CRS",
                                        "CONVERTED_COORDINATE_RANGE",
                                        "The converted geometry is outside the WGS84 degree ranges. Check the source CRS and axis order.",
                                        position,
                                        "EPSG:4326 degree ranges checked on the full trial conversion within analysis limits"));
                            }
                        }
                    }
                    List<Map<String, Object>> features = new ArrayList<>();
                    for (SpatialResource resource : values.stream().limit(limit).toList()) {
                        Map<String, Object> converted = new LinkedHashMap<>();
                        converted.put("id", resource.getId());
                        converted.put("name", resource.getName());
                        converted.put("startDate", resource.getStartDate().orElse(null));
                        converted.put("endDate", resource.getEndDate().orElse(null));
                        converted.put("attributes", resource.getAttributes().orElse(Map.of()));
                        Object geometry = null;
                        if (resource.getGeom() != null) {
                            StringWriter writer = new StringWriter();
                            new GeometryJSON(12).write(resource.getGeom(), writer);
                            geometry = mapper.readTree(writer.toString());
                        }
                        converted.put("geometry", geometry);
                        result.rows.add(new PreviewRow(positions.getOrDefault(resource.getId(), List.of()), converted));
                        Map<String, Object> feature = new LinkedHashMap<>();
                        feature.put("type", "Feature");
                        feature.put("id", resource.getId());
                        feature.put("geometry", geometry);
                        feature.put("properties", converted);
                        features.add(feature);
                    }
                    result.featureCollection.put("features", features);
                }
            }
            result.truncated = total > limit;
            monitor.getFailedConversions()
                    .forEach((id, messages) -> messages.forEach(message -> result.findings.add(finding(
                            "WARNING",
                            "CONVERSION",
                            "CONVERSION_FAILED",
                            message,
                            positions.getOrDefault(id, List.of()).stream()
                                    .findFirst()
                                    .orElse(null),
                            "Existing converter and FeatureDecoder"))));
            monitor.getIncidents()
                    .forEach((id, messages) -> messages.forEach(message -> result.findings.add(finding(
                            "WARNING",
                            "CONVERSION",
                            "CONVERSION_INCIDENT",
                            message,
                            positions.getOrDefault(id, List.of()).stream()
                                    .findFirst()
                                    .orElse(null),
                            "Existing converter and FeatureDecoder"))));
            if (!aggregationTargets.isEmpty() && !monitor.getFailedConversions().isEmpty()) {
                result.findings.add(finding(
                        "ERROR",
                        "AGGREGATION",
                        "AGGREGATION_CONVERSION_INCOMPLETE",
                        "Some source records failed conversion for aggregation.",
                        null,
                        "Full conversion before approving aggregation"));
            }
            monitor.getFailedAggregations()
                    .forEach((id, messages) -> messages.forEach(message -> result.findings.add(finding(
                            "ERROR",
                            "AGGREGATION",
                            "AGGREGATION_FAILED",
                            message,
                            null,
                            "Existing ImportMonitor for target " + id))));
            AnalysisBudget.check();
            IndicatorPreviewMap.populate(result, reference, validIndicatorKeys, mapper);
            return result;
        }
    }

    /** Definitions reuse the existing update body; resource identity is inherited, never supplied per row. */
    public static List<Target> aggregationTargets(
            PreviewRequest request, UnaryOperator<String> resolveSpatialUnit) {
        if (request.aggregations == null || request.aggregations.isEmpty()) {
            return List.of();
        }
        if (request.target == null
                || !"INDICATOR".equals(request.target.resourceType())
                || request.indicatorPropertyMapping == null
                || request.spatialPropertyMapping != null) {
            throw new AnalysisRejectedException("Aggregation is allowed only for an existing indicator.");
        }
        try {
            EntityValidator.validateAggregations(
                    request.target.resourceId(), request.target.spatialUnitId(), request.aggregations, false);
        } catch (ImportParameterException invalid) {
            throw new AnalysisRejectedException(400, "AGGREGATION_INVALID", invalid.getMessage());
        }
        Set<String> ids = new HashSet<>();
        List<Target> targets = new ArrayList<>();
        for (AggregationType definition : request.aggregations) {
            String id =
                    resolveSpatialUnit.apply(definition.getIndicatorPutBody().getApplicableSpatialUnit());
            if (id == null || id.isBlank() || id.equals(request.target.spatialUnitId()) || !ids.add(id)) {
                throw new AnalysisRejectedException(
                        400,
                        "AGGREGATION_INVALID",
                        "Aggregation targets must be unique and differ from the source spatial unit.");
            }
            targets.add(new Target("INDICATOR", request.target.resourceId(), id));
        }
        return targets;
    }

    private void validateAggregationSource(Document doc, PreviewRequest request, Preview result) {
        if (request.aggregations == null) {
            return;
        }
        for (AggregationType definition : request.aggregations) {
            String key = definition.getSpatialReferenceKeyProperty();
            Map<String, String> parents = new HashMap<>();
            for (SourceRow row : doc.sourceRows) {
                AnalysisBudget.check();
                Object raw = row.values().get(key);
                if (raw == null || raw.toString().isBlank()) {
                    result.findings.add(finding(
                            "ERROR",
                            "AGGREGATION",
                            "AGGREGATION_KEY_MISSING",
                            "Aggregation key missing in column " + key + ".",
                            row.sourcePosition(),
                            "Detected source column and non-empty keys"));
                    return;
                }
                String base = String.valueOf(
                        row.values().get(request.indicatorPropertyMapping.getSpatialReferenceKeyProperty()));
                String prior = parents.putIfAbsent(base, raw.toString());
                if (prior != null && !prior.equals(raw.toString())) {
                    result.findings.add(finding(
                            "ERROR",
                            "AGGREGATION",
                            "AGGREGATION_KEY_CONFLICT",
                            "A source area maps to multiple target areas in column " + key + ".",
                            row.sourcePosition(),
                            "Unique group mapping from the existing FeatureDecoder"));
                    return;
                }
            }
        }
    }

    private void aggregate(
            Document doc,
            PreviewRequest request,
            Preview result,
            List<IndicatorValue> values,
            int limit,
            List<Target> targets,
            Map<String, Reference> references)
            throws Exception {
        boolean allowNull = Boolean.TRUE.equals(request.indicatorPropertyMapping.getKeepMissingOrNullValueIndicator());
        for (int index = 0; index < request.aggregations.size(); index++) {
            AnalysisBudget.check();
            AggregationType definition = request.aggregations.get(index);
            String key = definition.getSpatialReferenceKeyProperty();
            AggregationPreview output = new AggregationPreview();
            output.target = targets.get(index);
            output.aggregateFunction = definition.getAggregateFunction();
            output.spatialReferenceKeyProperty = key;
            output.checkedRows = doc.sourceRows.size();
            result.aggregations.add(output);
            Map<String, List<Position>> positions = new LinkedHashMap<>();
            Map<String, String> expected = new HashMap<>();
            for (SourceRow row : doc.sourceRows) {
                AnalysisBudget.check();
                String parent = String.valueOf(row.values().get(key));
                List<Position> examples = positions.computeIfAbsent(parent, k -> new ArrayList<>());
                if (examples.size() < 5) {
                    examples.add(row.sourcePosition());
                }
                expected.put(
                        String.valueOf(
                                row.values().get(request.indicatorPropertyMapping.getSpatialReferenceKeyProperty())),
                        parent);
            }
            for (IndicatorValue value : values) {
                AnalysisBudget.check();
                if (!validator.isValid(value, allowNull)
                        || value.getTimeSeriesValueList().stream().anyMatch(v -> v.getTimestamp() == null)
                        || value.getUpperSpatialUnitReferences() == null
                        || !expected.containsKey(value.getSpatialReferenceKey())
                        || !Objects.equals(
                                expected.get(value.getSpatialReferenceKey()),
                                value.getUpperSpatialUnitReferences().get(key))) {
                    output.findings.add(finding(
                            "ERROR",
                            "AGGREGATION",
                            "AGGREGATION_REFERENCE_LOST",
                            "A converted source area lacks a complete and valid group key and time reference.",
                            null,
                            "Source mapping checked against the existing converter overload"));
                }
            }
            if (!expected.keySet()
                    .equals(values.stream()
                            .map(IndicatorValue::getSpatialReferenceKey)
                            .collect(Collectors.toSet()))) {
                output.findings.add(finding(
                        "ERROR",
                        "AGGREGATION",
                        "AGGREGATION_SOURCE_LOST",
                        "Some source areas are missing after conversion.",
                        null,
                        "Full source within analysis limits compared with converter output"));
            }
            if (output.findings.isEmpty()) {
                List<IndicatorValue> calculated =
                        new IndicatorCalculator().aggregate(values, definition.getAggregateFunction(), key);
                calculated.sort(Comparator.comparing(IndicatorValue::getSpatialReferenceKey));
                output.totalRows = calculated.size();
                output.truncated = calculated.size() > limit;
                if (calculated.isEmpty()) {
                    output.findings.add(finding(
                            "ERROR",
                            "AGGREGATION",
                            "AGGREGATION_EMPTY",
                            "No aggregates were calculated.",
                            null,
                            "Existing IndicatorCalculator"));
                }
                for (IndicatorValue value : calculated) {
                    AnalysisBudget.check();
                    value.getTimeSeriesValueList().sort(Comparator.comparing(TimeseriesValue::getTimestamp));
                }
                for (IndicatorValue value : calculated.stream().limit(limit).toList()) {
                    output.rows.add(
                            new PreviewRow(positions.getOrDefault(value.getSpatialReferenceKey(), List.of()), value));
                }
                DomainChecks.evaluateIndicators(
                        calculated,
                        positions,
                        references.getOrDefault(output.target.spatialUnitId(), new Reference()),
                        output.findings);
                output.findings.add(finding(
                        "NOTE",
                        "AGGREGATION",
                        "AGGREGATION_CALCULATED",
                        "Results were calculated without saving. Source positions are limited to five examples per result.",
                        null,
                        "IndicatorCalculator, full source within analysis limits, " + definition.getAggregateFunction()));
            }
            result.findings.addAll(output.findings.stream()
                    .filter(f -> "ERROR".equals(f.severity()))
                    .toList());
        }
    }

    private void finalValidationFailure(Preview result, Map<String, List<Position>> positions, String key) {
        result.findings.add(finding(
                "WARNING",
                "CONVERSION",
                "FINAL_VALIDATION_FAILED",
                "The converted result failed the required validation for the existing import path. Check the key, name, geometry, time series value, and date.",
                positions.getOrDefault(key, List.of()).stream().findFirst().orElse(null),
                "Existing EntityValidator on the full trial conversion within analysis limits"));
    }
}
