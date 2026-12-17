package org.n52.kommonitor.importer.analysis;

import static org.n52.kommonitor.importer.analysis.AnalysisModels.Column;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Document;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Position;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.SourceRow;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Structure;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Suggestion;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.finding;

import com.opencsv.CSVParserBuilder;
import com.opencsv.CSVReader;
import com.opencsv.CSVReaderBuilder;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.nio.charset.Charset;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.n52.kommonitor.importer.converter.JsonObjectArrayParser;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.utils.FileUtils;
import org.n52.kommonitor.models.TimeseriesMappingType;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Bounded structural inspection with the same OpenCSV, POI and charset detector as the converters. */
public class StructureAnalyzer {

    public static final int SAMPLE_ROWS = 1000;
    private final ObjectMapper mapper = new ObjectMapper();

    public Document analyze(byte[] bytes, String mime, String encoding, String separator, String sheet, String crs)
            throws Exception {
        return analyze(() -> new ByteArrayInputStream(bytes), mime, encoding, separator, sheet, crs);
    }

    @FunctionalInterface
    public interface Input {
        InputStream open() throws IOException;
    }

    public Document analyze(Input source, String mime, String encoding, String separator, String sheet, String crs)
            throws Exception {
        Document doc = new Document();
        doc.mimeType = mime;
        try (InputStream input = source.open()) {
            if (encoding != null && !encoding.isBlank()) {
                doc.encoding = Charset.forName(encoding).name();
            } else if ("text/csv".equals(mime)) {
                doc.encoding = FileUtils.getCsvEncoding(input);
            } else {
                doc.encoding = FileUtils.getInputStreamEncoding(new BufferedInputStream(input));
            }
        }
        if (doc.encoding == null) {
            doc.encoding = "UTF-8";
        }
        doc.crs = crs;
        doc.crsReason = crs == null
                ? "No coordinate reference system could be determined from the source."
                : "Selected by the user. Confirm that the selection is appropriate.";
        try {
            if (mime.equals("text/csv")) {
                doc.sourceRows = new RowStore();
                try {
                    csv(source, separator, doc);
                } catch (Exception e) {
                    doc.close();
                    throw e;
                }
            } else if (mime.equals("application/vnd.ms-excel")) {
                throw new AnalysisRejectedException(
                        400,
                        "XLS_NOT_SUPPORTED",
                        "XLS is not supported. Save the file as XLSX.");
            } else if (mime.equals("application/excel-spreadsheet")
                    || mime.equals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")) {
                try (InputStream input = source.open()) {
                    excel(input.readAllBytes(), sheet, doc);
                }
            } else if (mime.equals("application/geo+json") || mime.equals("application/json")) {
                boolean array;
                try (InputStream input = new FilterInputStream(source.open()) {
                            @Override
                            public int read() throws IOException {
                                AnalysisBudget.check();
                                return in.read();
                            }

                            @Override
                            public int read(byte[] bytes, int offset, int length) throws IOException {
                                AnalysisBudget.check();
                                return in.read(bytes, offset, length);
                            }
                        };
                        JsonParser parser = mapper.createParser(input)) {
                    array = parser.nextToken() == JsonToken.START_ARRAY;
                }
                if (array && mime.equals("application/json")) {
                    jsonObjects(source, doc);
                } else {
                    try (InputStream input = source.open()) {
                        geojson(input.readAllBytes(), doc);
                    }
                }
            } else {
                throw new AnalysisRejectedException("The selected format requires the registered geospatial converter.");
            }
            finish(doc);
            return doc;
        } catch (Exception failure) {
            doc.close();
            throw failure;
        }
    }

    private void csv(Input source, String separator, Document doc) throws Exception {
        char delimiter;
        if (separator != null) {
            if (separator.length() != 1
                    || separator.charAt(0) == '"'
                    || separator.charAt(0) == '\n'
                    || separator.charAt(0) == '\r') {
                throw new AnalysisRejectedException("The separator must be exactly one allowed character.");
            }
            delimiter = separator.charAt(0);
        } else {
            delimiter = detectSeparator(source, doc);
        }
        doc.separator = String.valueOf(delimiter);
        doc.selectedStructure = "table";
        try (PushbackReader input =
                new PushbackReader(new InputStreamReader(source.open(), Charset.forName(doc.encoding)))) {
            int first = input.read();
            if (first != -1 && first != '\uFEFF') {
                input.unread(first);
            }
            try (CSVReader reader = new CSVReaderBuilder(input)
                    .withCSVParser(
                            new CSVParserBuilder().withSeparator(delimiter).build())
                    .build()) {
                String[] headers = reader.readNext();
                validateHeaders(headers);
                String[] row;
                while (true) {
                    long line = reader.getLinesRead() + 1;
                    row = reader.readNext();
                    if (row == null) {
                        break;
                    }
                    if (Arrays.stream(row).allMatch(String::isBlank)) {
                        continue;
                    }
                    Position pos = new Position("table", line, null);
                    if (row.length != headers.length) {
                        doc.findings.add(finding(
                                "WARNING",
                                "STRUCTURE",
                                "ROW_WIDTH",
                                "The row has an unexpected number of columns.",
                                pos,
                                "OpenCSV record width"));
                    }
                    Map<String, Object> values = new LinkedHashMap<>();
                    for (int c = 0; c < headers.length; c++) {
                        values.put(headers[c], c < row.length ? row[c] : null);
                    }
                    addRow(doc, new SourceRow(pos, values, null));
                }
                doc.structures.add(structure("table", Arrays.asList(headers), doc.sourceRows));
            }
        }
    }

    private char detectSeparator(Input source, Document doc) throws Exception {
        int best = -1;
        char result = ',';
        int ties = 0;
        for (char candidate : new char[] {',', ';', '\t', '|'}) {
            try (CSVReader reader = new CSVReaderBuilder(
                            new InputStreamReader(source.open(), Charset.forName(doc.encoding)))
                    .withCSVParser(
                            new CSVParserBuilder().withSeparator(candidate).build())
                    .build()) {
                String[] head = reader.readNext();
                int columns = head == null ? 0 : head.length;
                int consistent = 0;
                String[] row;
                for (int i = 0; i < 20 && (row = reader.readNext()) != null; i++) {
                    if (row.length == columns) {
                        consistent++;
                    }
                }
                int score = columns > 1 ? columns * 100 + consistent : 0;
                if (score > best) {
                    best = score;
                    result = candidate;
                    ties = 1;
                } else if (score == best) {
                    ties++;
                }
            }
        }
        doc.findings.add(finding(
                "NOTE",
                "STRUCTURE",
                "SEPARATOR_DETECTED",
                "Separator suggested from the column count and consistent record widths.",
                null,
                "OpenCSV, first 20 records, highest consistent column count"));
        if (ties > 1) {
            doc.findings.add(finding(
                    "DECISION",
                    "STRUCTURE",
                    "SEPARATOR_AMBIGUOUS",
                    "The separator is ambiguous. Confirm it explicitly.",
                    null,
                    "Comparison of comma, semicolon, tab, and pipe"));
        }
        return result;
    }

    private void excel(byte[] bytes, String selected, Document doc) throws Exception {
        boundWorkbookArchive(bytes);
        doc.encoding = "UTF-8";
        try (Workbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {

            Sheet active = selected == null ? workbook.getSheetAt(0) : workbook.getSheet(selected);
            if (active == null) {
                throw new AnalysisRejectedException("Selected XLSX worksheet does not exist.");
            }
            doc.selectedStructure = active.getSheetName();
            DataFormatter formatter = new DataFormatter();
            for (Sheet tab : workbook) {
                Row header = tab.getRow(0);
                if (header == null) {
                    doc.structures.add(new Structure(tab.getSheetName(), List.of(), 0));
                    continue;
                }
                String[] headers = new String[header.getLastCellNum()];
                for (int c = 0; c < headers.length; c++) {
                    headers[c] = formatter.formatCellValue(header.getCell(c));
                }
                validateHeaders(headers);
                List<SourceRow> rows = new ArrayList<>();
                long rowCount = 0;
                for (int r = 1; r <= tab.getLastRowNum(); r++) {
                    Row row = tab.getRow(r);
                    if (row == null) {
                        continue;
                    }
                    Map<String, Object> values = new LinkedHashMap<>();
                    for (int c = 0; c < headers.length; c++) {
                        Cell cell = row.getCell(c);
                        values.put(headers[c], formatter.formatCellValue(cell));
                        if (tab == active && cell != null && cell.getCellType() == CellType.FORMULA) {
                            doc.findings.add(finding(
                                    "WARNING",
                                    "STRUCTURE",
                                    "FORMULA_UNEVALUATED",
                                    "Formula cells are read as formula text, as in the existing import converter. Obtain numeric source values from the data provider.",
                                    new Position(tab.getSheetName(), r + 1, null),
                                    "POI DataFormatter without FormulaEvaluator, as in the existing converter"));
                        }
                    }
                    if (values.values().stream().allMatch(v -> v.toString().isBlank())) {
                        continue;
                    }
                    SourceRow sourceRow = new SourceRow(new Position(tab.getSheetName(), r + 1, null), values, null);
                    rowCount++;
                    if (rows.size() < SAMPLE_ROWS) {
                        rows.add(sourceRow);
                    }
                    if (tab == active) {
                        addRow(doc, sourceRow);
                    }
                }
                Structure sampled = structure(tab.getSheetName(), Arrays.asList(headers), rows);
                doc.structures.add(new Structure(sampled.name(), sampled.columns(), rowCount));
            }
            if (workbook.getNumberOfSheets() > 1 && selected == null) {
                doc.findings.add(finding(
                        "DECISION",
                        "STRUCTURE",
                        "SHEET_SELECTION",
                        "Multiple worksheets found. The first is selected by default. Confirm the selection.",
                        null,
                        "Worksheet catalog from XLSX"));
            }
        }
    }

    private void boundWorkbookArchive(byte[] bytes) throws IOException {
        long total = 0;
        int entries = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            byte[] buffer = new byte[8192];
            while ((entry = zip.getNextEntry()) != null) {
                ++entries;
                int count;
                while ((count = zip.read(buffer)) != -1) {
                    total += count;
                    AnalysisBudget.check();
                    if (total > Math.max(1, bytes.length) * 100L) {
                        throw new AnalysisRejectedException(413, "XLSX exceeds the compression ratio limit of 100.");
                    }
                }
            }
            if (entries == 0) {
                throw new AnalysisRejectedException("Invalid XLSX archive structure.");
            }
        }
    }

    private void jsonObjects(Input source, Document doc) throws Exception {
        JsonObjectArrayParser.Table table;
        try (InputStream input = source.open()) {
            table = JsonObjectArrayParser.parse(input);
        } catch (JsonObjectArrayParser.FormatException invalid) {
            throw new AnalysisRejectedException(400, "JSON_ARRAY_INVALID", invalid.getMessage());
        }
        doc.encoding = "UTF-8";
        doc.selectedStructure = "objects";
        for (JsonObjectArrayParser.Row row : table.rows()) {
            addRow(doc, new SourceRow(new Position("objects", row.position(), null), row.values(), null));
        }
        doc.structures.add(structure("objects", table.columns(), doc.sourceRows));
        for (String field : table.columns()) {
            if (field.startsWith("DATE_")) {
                try {
                    String date = field.substring(5);
                    if (!date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                        throw new IllegalArgumentException();
                    }
                    doc.timeseriesSuggestions.add(new TimeseriesMappingType()
                            .indicatorValueProperty(field)
                            .timestamp(LocalDate.parse(date)));
                } catch (Exception invalid) {
                    Position position = doc.sourceRows.stream()
                            .filter(row -> row.values().containsKey(field))
                            .map(SourceRow::sourcePosition)
                            .findFirst()
                            .orElse(null);
                    doc.findings.add(finding(
                            "WARNING",
                            "STRUCTURE",
                            "INVALID_DATE_FIELD",
                            "Invalid DATE_YYYY-MM-DD field '" + field + "'.",
                            position,
                            "Strict ISO date in JSON field name"));
                }
            }
        }
    }

    private void geojson(byte[] bytes, Document doc) throws Exception {
        JsonNode root = mapper.readTree(new String(bytes, Charset.forName(doc.encoding)));
        if (!root.path("type").asText().equals("FeatureCollection")
                || !root.path("features").isArray()) {
            throw new AnalysisRejectedException("GeoJSON FeatureCollection required.");
        }
        doc.selectedStructure = "features";
        LinkedHashSet<String> columns = new LinkedHashSet<>();
        int index = 0;
        for (JsonNode feature : root.path("features")) {
            if (!feature.path("type").asText().equals("Feature")) {
                throw new AnalysisRejectedException("Invalid GeoJSON Feature entry.");
            }
            Map<String, Object> values = feature.path("properties").isObject()
                    ? mapper.convertValue(feature.path("properties"), LinkedHashMap.class)
                    : new LinkedHashMap<>();
            if (index < SAMPLE_ROWS) {
                columns.addAll(values.keySet());
            }
            Object geometry = feature.path("geometry").isObject()
                    ? mapper.convertValue(feature.path("geometry"), Map.class)
                    : null;
            addRow(
                    doc,
                    new SourceRow(
                            new Position(
                                    "features",
                                    ++index,
                                    feature.has("id") ? feature.get("id").asText() : null),
                            values,
                            geometry));
            if (geometry != null) {
                doc.geometryTypes.add(feature.path("geometry").path("type").asText());
                extent(feature.path("geometry").path("coordinates"), doc);
            }
        }
        doc.structures.add(structure("features", new ArrayList<>(columns), doc.sourceRows));
        if (root.has("crs")) {
            String declared = root.path("crs").path("properties").path("name").asText(null);
            if (declared != null) {
                if (doc.crs != null && !doc.crs.equals(declared)) {
                    doc.findings.add(finding(
                            "DECISION",
                            "CRS",
                            "CRS_CONFLICT",
                            "The source CRS differs from the selected CRS.",
                            null,
                            "Comparison of GeoJSON crs and the selected CRS"));
                }
                if (doc.crs == null) {
                    doc.crs = declared;
                }
                doc.crsReason = "CRS from the GeoJSON crs declaration. Confirm before conversion.";
            }
        } else if (doc.crs == null) {
            doc.crs = "EPSG:4326";
            doc.crsReason = "GeoJSON without a legacy crs member uses WGS84 per RFC 7946. Location accuracy is unverified.";
        }
    }

    public static void addRow(Document doc, SourceRow row) {
        AnalysisBudget.check();
        doc.sourceRows.add(row);
    }

    public static Structure structure(String name, List<String> names, List<SourceRow> rows) {
        List<Column> columns = new ArrayList<>();
        for (String column : names) {
            List<Object> values;
            try (Stream<SourceRow> stream = rows.stream()) {
                values = stream.limit(SAMPLE_ROWS)
                        .map(r -> r.values().get(column))
                        .filter(v -> v != null && !v.toString().isBlank())
                        .toList();
            }
            String format = dateFormat(values);
            String type = values.isEmpty()
                    ? "UNKNOWN"
                    : format != null
                            ? "DATE"
                            : values.stream().allMatch(v -> number(v.toString())) ? "NUMBER" : "STRING";
            columns.add(new Column(
                    column,
                    type,
                    values.stream().distinct().limit(3).toList(),
                    values.size() < Math.min(rows.size(), SAMPLE_ROWS),
                    format));
        }
        return new Structure(name, columns, rows.size());
    }

    public static void finish(Document doc) {
        if ("EPSG:4326".equalsIgnoreCase(doc.crs)
                && doc.extent != null
                && (doc.extent[0] < -180 || doc.extent[2] > 180 || doc.extent[1] < -90 || doc.extent[3] > 90)) {
            doc.findings.add(finding(
                    "DECISION",
                    "CRS",
                    "CRS_COORDINATE_RANGE",
                    "The source extent is outside the longitude and latitude ranges. Confirm the source CRS and axis order.",
                    null,
                    "EPSG:4326, longitude from -180 to 180 and latitude from -90 to 90. No automatic correction."));
        }
        try (Stream<SourceRow> rows = doc.sourceRows.stream()) {
            doc.sampleRows = new ArrayList<>(rows.limit(SAMPLE_ROWS).toList());
        }
        doc.truncated = doc.sourceRows.size() > SAMPLE_ROWS;
        doc.structures.stream()
                .filter(s -> s.name().equals(doc.selectedStructure))
                .findFirst()
                .ifPresent(s -> {
                    for (Column col : s.columns()) {
                        String n = col.name().toLowerCase(Locale.ROOT);
                        boolean key = n.matches(".*(ags|schl(?:ü|ue|u)ssel|(^|_)id|gebietskey|spatialreference).*"),
                                time = n.matches(".*(date|datum|zeit|year|jahr|time).*"),
                                value = n.matches(".*(wert|value|anzahl|indicator).*"),
                                name = n.matches(".*(name|bezeichnung).*");
                        if (key) {
                            doc.suggestions.add(new Suggestion(
                                    "KEY",
                                    col.name(),
                                    "The column name suggests an area key. Text values and leading zeros are preserved.",
                                    "NAME"));
                        }
                        if ((time || col.type().equals("DATE"))
                                && !("objects".equals(doc.selectedStructure)
                                        && col.name().startsWith("DATE_"))) {
                            doc.suggestions.add(new Suggestion(
                                    "TIME",
                                    col.name(),
                                    col.type().equals("DATE")
                                            ? "Non-empty values match the suggested date format "
                                                    + col.dateFormat() + "."
                                            : "The column name suggests a time reference. Confirm the date format.",
                                    time && col.type().equals("DATE")
                                            ? "NAME_AND_CONTENT"
                                            : time ? "NAME" : "CONTENT"));
                        }
                        if (col.type().equals("NUMBER") && !key && !time) {
                            doc.suggestions.add(new Suggestion(
                                    "VALUE",
                                    col.name(),
                                    "Non-empty values can be parsed as numbers. Confirm their meaning.",
                                    value ? "NAME_AND_CONTENT" : "CONTENT"));
                        }
                        if (name) {
                            doc.suggestions.add(new Suggestion(
                                    "NAME", col.name(), "The column name suggests a label.", "NAME"));
                        }
                    }
                });
        if (doc.sourceRows.isEmpty()) {
            doc.findings.add(finding(
                    "ERROR",
                    "STRUCTURE",
                    "EMPTY_SOURCE",
                    "No data rows found.",
                    null,
                    "Number of source records read"));
        }
    }

    private static void validateHeaders(String[] headers) {
        if (headers == null || headers.length == 0) {
            throw new AnalysisRejectedException("No header row found.");
        }
        Set<String> unique = new HashSet<>();
        for (String h : headers) {
            if (h == null || h.isBlank() || !unique.add(h)) {
                throw new AnalysisRejectedException(
                        "Correct empty or duplicate column names in the source.");
            }
        }
    }

    static boolean number(String value) {
        try {
            return Float.isFinite(FeatureDecoder.parsePropertyValueAsFloat(value));
        } catch (Exception e) {
            return false;
        }
    }

    static boolean isoDate(String value) {
        try {
            LocalDate.parse(value);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String dateFormat(List<Object> values) {
        if (values.isEmpty()) {
            return null;
        }
        for (String format : List.of("yyyy-MM-dd", "dd.MM.yyyy", "d.M.yyyy")) {
            if (values.stream().allMatch(v -> {
                try {
                    FeatureDecoder.parsePropertyValueAsDate(v, format);
                    return true;
                } catch (Exception e) {
                    return false;
                }
            })) {
                return format;
            }
        }
        return null;
    }

    private void extent(JsonNode node, Document doc) {
        if (!node.isArray()) {
            return;
        }
        if (node.size() >= 2 && node.get(0).isNumber() && node.get(1).isNumber()) {
            double x = node.get(0).asDouble(), y = node.get(1).asDouble();
            if (doc.extent == null) {
                doc.extent = new double[] {x, y, x, y};
            } else {
                doc.extent[0] = Math.min(doc.extent[0], x);
                doc.extent[1] = Math.min(doc.extent[1], y);
                doc.extent[2] = Math.max(doc.extent[2], x);
                doc.extent[3] = Math.max(doc.extent[3], y);
            }
        } else {
            for (JsonNode child : node) {
                extent(child, doc);
            }
        }
    }
}
