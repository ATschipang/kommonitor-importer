package org.n52.kommonitor.importer.analysis;

import static org.n52.kommonitor.importer.analysis.AnalysisModels.Finding;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Preview;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Reference;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

import org.geotools.api.referencing.FactoryException;
import org.geotools.api.referencing.operation.MathTransform;
import org.geotools.api.referencing.operation.TransformException;
import org.geotools.geojson.geom.GeometryJSON;
import org.geotools.geometry.jts.JTS;
import org.geotools.referencing.CRS;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Draws the available authorized outlines for converted areas without inferring dated boundaries. */
final class IndicatorPreviewMap {

    private static final int MAX_FEATURES = 100;
    private static final int MAX_GEOMETRIES_CHECKED = 200;
    private static final int MAX_GEOMETRY_CHARS = 256 * 1024;
    private static final int MAX_MAP_BYTES = 1024 * 1024;
    private static final long MAP_WORK_NANOS = TimeUnit.SECONDS.toNanos(2);

    private IndicatorPreviewMap() {}

    static boolean hasTimeForMap() {
        // Reserve request time for required preview work, including releasing the source snapshot.
        return AnalysisBudget.hasTimeRemaining(1000);
    }

    static void populate(Preview preview, Reference reference, Set<String> keys, ObjectMapper mapper) {
        if (reference.keys == null || keys.isEmpty()) {
            return;
        }
        if (!hasTimeForMap()) {
            addTruncationFinding(preview, 0);
            return;
        }

        long started = System.nanoTime();
        Integer srid = reference.geometrySrid;
        MathTransform transform = null;
        if (srid != null && srid != 4326) {
            try {
                transform = CRS.findMathTransform(CRS.decode("EPSG:" + srid, true), CRS.decode("EPSG:4326", true));
            } catch (FactoryException unavailable) {
                srid = null;
            }
        }

        GeometryJSON codec = new GeometryJSON(12);
        List<Map<String, Object>> features = new ArrayList<>();
        long incomplete = 0;
        int candidates = 0;
        int inputChars = 0;
        int outputBytes = 48; // FeatureCollection envelope
        boolean truncated = false;
        areas:
        for (String key : new TreeSet<>(keys)) {
            if (!hasTimeForMap() || System.nanoTime() - started >= MAP_WORK_NANOS) {
                truncated = true;
                break;
            }
            if (!reference.keys.contains(key)) {
                continue;
            }
            Map<JsonNode, String> geometries = reference.geometriesByKey.getOrDefault(key, Map.of());
            boolean missing = srid == null || geometries.isEmpty();
            if (srid != null) {
                for (Map.Entry<JsonNode, String> outline : geometries.entrySet()) {
                    if (features.size() >= MAX_FEATURES
                            || candidates++ >= MAX_GEOMETRIES_CHECKED
                            || !hasTimeForMap()
                            || System.nanoTime() - started >= MAP_WORK_NANOS) {
                        truncated = true;
                        break areas;
                    }
                    int inputBudget = Math.min(MAX_GEOMETRY_CHARS, MAX_MAP_BYTES - inputChars);
                    GeometryBuffer input = new GeometryBuffer(inputBudget);
                    try {
                        mapper.writeValue(input, outline.getKey());
                    } catch (JacksonException failure) {
                        if (!input.limitReached) {
                            throw failure;
                        }
                        truncated = true;
                        inputChars += inputBudget;
                        if (inputChars == MAX_MAP_BYTES) {
                            break areas;
                        }
                        continue;
                    }
                    inputChars += input.length();
                    JsonNode projected = project(input.toString(), transform, codec, mapper);
                    if (projected == null) {
                        missing = true;
                        continue;
                    }
                    String name = outline.getValue();
                    Map<String, String> properties =
                            name.isEmpty() ? Map.of() : Map.of("name", name);
                    Map<String, Object> feature =
                            Map.of("type", "Feature", "id", key, "geometry", projected, "properties", properties);
                    int featureBytes = mapper.writeValueAsBytes(feature).length + 1;
                    if (featureBytes > MAX_MAP_BYTES - outputBytes) {
                        truncated = true;
                        break areas;
                    }
                    outputBytes += featureBytes;
                    features.add(feature);
                }
            }
            if (missing) {
                incomplete++;
            }
        }
        preview.featureCollection.put("features", features);
        if (incomplete > 0) {
            preview.findings.add(new Finding(
                    "NOTE",
                    "MAP",
                    "INDICATOR_MAP_INCOMPLETE",
                    "At least one affected spatial feature has no outline that can be displayed.",
                    null,
                    "Authorized target geometries in EPSG:4326",
                    "FULL",
                    incomplete,
                    null,
                    List.of(),
                    null));
        }
        if (truncated) {
            addTruncationFinding(preview, features.size());
        }
    }

    private static void addTruncationFinding(Preview preview, int featureCount) {
        preview.findings.add(new Finding(
                "NOTE",
                "MAP",
                "INDICATOR_MAP_TRUNCATED",
                "The map preview shows only some areas due to preview limits.",
                null,
                "Map outlines limited by preview settings",
                "SAMPLE",
                featureCount,
                null,
                List.of(),
                null));
    }

    private static JsonNode project(String source, MathTransform transform, GeometryJSON codec, ObjectMapper mapper) {
        try {
            Geometry geometry = codec.read(new StringReader(source));
            if (geometry == null || geometry.isEmpty()) {
                return null;
            }
            if (transform != null) {
                geometry = JTS.transform(geometry, transform);
            }
            Envelope bounds = geometry.getEnvelopeInternal();
            if (!Double.isFinite(bounds.getMinX())
                    || !Double.isFinite(bounds.getMaxX())
                    || !Double.isFinite(bounds.getMinY())
                    || !Double.isFinite(bounds.getMaxY())
                    || bounds.getMinX() < -180
                    || bounds.getMaxX() > 180
                    || bounds.getMinY() < -90
                    || bounds.getMaxY() > 90
                    || !geometry.isValid()) {
                return null;
            }
            StringWriter output = new StringWriter();
            codec.write(geometry, output);
            return mapper.readTree(output.toString());
        } catch (IOException | TransformException | IllegalArgumentException invalid) {
            return null;
        }
    }

    /** Avoid constructing an unbounded JSON string before applying the per-geometry limit. */
    private static final class GeometryBuffer extends Writer {

        private final StringBuilder buffer = new StringBuilder();
        private final int limit;
        private boolean limitReached;

        private GeometryBuffer(int limit) {
            this.limit = limit;
        }

        @Override
        public void write(char[] data, int offset, int length) throws IOException {
            if (length > limit - buffer.length()) {
                limitReached = true;
                throw new IOException("Geometry preview limit reached");
            }
            buffer.append(data, offset, length);
        }

        int length() {
            return buffer.length();
        }

        @Override
        public String toString() {
            return buffer.toString();
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
    }
}
