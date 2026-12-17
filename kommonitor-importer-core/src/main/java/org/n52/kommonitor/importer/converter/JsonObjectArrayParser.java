package org.n52.kommonitor.importer.converter;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import org.geotools.api.feature.simple.SimpleFeatureType;
import org.geotools.feature.DefaultFeatureCollection;
import org.geotools.feature.simple.SimpleFeatureBuilder;
import org.geotools.feature.simple.SimpleFeatureTypeBuilder;
import org.n52.kommonitor.importer.analysis.AnalysisBudget;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.TokenStreamLocation;
import tools.jackson.core.exc.JacksonIOException;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.core.json.JsonFactory;

/** One bounded, flat JSON reader for inspection and the existing indicator decoder. */
public final class JsonObjectArrayParser {

    public static final long MAX_BYTES = 20L * 1024 * 1024;
    public static final int MAX_ROWS = 100000;
    public static final int MAX_COLUMNS = 1000;
    public static final long MAX_CELLS = 5_000_000;
    /** Safe structural explanation containing positions/field names, never source values or paths. */
    public static final class FormatException extends IOException {

        public FormatException(String message) {
            super(message);
        }
    }

    public record Row(long position, Map<String, Object> values) {}

    public record Table(List<String> columns, List<Row> rows) {
        public DefaultFeatureCollection features() {
            SimpleFeatureTypeBuilder type = new SimpleFeatureTypeBuilder();
            type.setName("objects");
            columns.forEach(column -> type.add(column, String.class));
            SimpleFeatureType schema = type.buildFeatureType();
            DefaultFeatureCollection collection = new DefaultFeatureCollection(null, schema);
            for (Row row : rows) {
                AnalysisBudget.check();
                SimpleFeatureBuilder feature = new SimpleFeatureBuilder(schema);
                columns.forEach(column -> feature.add(row.values().get(column)));
                collection.add(feature.buildFeature("objects." + row.position()));
            }
            return collection;
        }
    }

    private JsonObjectArrayParser() {}

    public static Table parse(InputStream source) throws IOException {
        FilterInputStream bounded = new FilterInputStream(source) {
            private long count;

            private void consumed(int n) throws IOException {
                AnalysisBudget.check();
                if (n > 0 && (count += n) > MAX_BYTES) {
                    throw new FormatException("JSON object array exceeds 20 MiB.");
                }
            }

            @Override
            public int read() throws IOException {
                int result = super.read();
                consumed(result < 0 ? 0 : 1);
                return result;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                int n = in.read(b, off, len);
                consumed(n);
                return n;
            }
        };
        PushbackReader reader = new PushbackReader(new InputStreamReader(
                bounded,
                StandardCharsets.UTF_8
                        .newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)));
        int first = reader.read();
        if (first != -1 && first != '\uFEFF') {
            reader.unread(first);
        }
        try (JsonParser parser = JsonFactory.builder()
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .build()
                .createParser(ObjectReadContext.empty(), reader)) {
            if (parser.nextToken() != JsonToken.START_ARRAY) {
                throw new FormatException("Flat JSON object array required.");
            }
            LinkedHashSet<String> columns = new LinkedHashSet<String>();
            ArrayList<JsonObjectArrayParser.Row> rows = new ArrayList<Row>();
            JsonToken token;
            while ((token = parser.nextToken()) != JsonToken.END_ARRAY) {
                AnalysisBudget.check();
                long row = rows.size() + 1L;
                if (row > MAX_ROWS) {
                    throw new FormatException("JSON object array exceeds 100000 rows.");
                }
                if (token != JsonToken.START_OBJECT) {
                    throw invalid(row, null, "object required");
                }
                Map<String, Object> values = new LinkedHashMap<>();
                while ((token = parser.nextToken()) != JsonToken.END_OBJECT) {
                    AnalysisBudget.check();
                    if (token != JsonToken.PROPERTY_NAME) {
                        throw invalid(row, null, "field name required");
                    }
                    String name = parser.currentName();
                    if (name.isBlank()) {
                        throw invalid(row, name, "empty field name");
                    }
                    columns.add(name);
                    if (columns.size() > MAX_COLUMNS) {
                        throw invalid(row, name, "more than 1000 columns");
                    }
                    token = parser.nextToken();
                    if (token == null || !token.isScalarValue()) {
                        throw invalid(row, name, "flat scalar or null required");
                    }
                    values.put(name, token == JsonToken.VALUE_NULL ? null : parser.getText());
                }
                rows.add(new Row(row, Collections.unmodifiableMap(values)));
            }
            if (parser.nextToken() != null) {
                throw new FormatException("Trailing JSON content after object array.");
            }
            if ((long) rows.size() * columns.size() > MAX_CELLS) {
                throw new FormatException("JSON object array exceeds " + MAX_CELLS + " cells (rows x columns).");
            }
            return new Table(List.copyOf(columns), List.copyOf(rows));
        } catch (JacksonIOException failure) {
            if (failure.getCause() != null) {
                throw failure.getCause();
            }
            throw new IOException("Could not read source JSON.", failure);
        } catch (StreamReadException invalid) {
            TokenStreamLocation location = invalid.getLocation();
            throw new FormatException(
                    "Invalid JSON syntax at line " + location.getLineNr() + ", column " + location.getColumnNr() + ".");
        }
    }

    private static IOException invalid(long row, String field, String reason) {
        return new FormatException(
                "JSON objects row " + row + (field == null ? "" : " field '" + field + "'") + ": " + reason + ".");
    }
}
