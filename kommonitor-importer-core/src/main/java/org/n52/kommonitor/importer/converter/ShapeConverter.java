package org.n52.kommonitor.importer.converter;

import org.geotools.api.data.DataStore;
import org.geotools.api.data.DataStoreFinder;
import org.geotools.api.data.FeatureSource;
import org.geotools.api.data.SimpleFeatureSource;
import org.geotools.data.simple.SimpleFeatureCollection;
import org.geotools.data.simple.SimpleFeatureIterator;
import org.geotools.feature.DefaultFeatureCollection;
import org.geotools.feature.FeatureCollection;
import org.geotools.feature.FeatureIterator;
import org.geotools.feature.simple.SimpleFeatureBuilder;
import org.geotools.referencing.CRS;
import org.n52.kommonitor.importer.analysis.AnalysisBudget;
import org.n52.kommonitor.importer.analysis.AnalysisRejectedException;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.entities.IndicatorValue;
import org.n52.kommonitor.importer.entities.SpatialResource;
import org.n52.kommonitor.importer.exceptions.ConverterException;
import org.n52.kommonitor.importer.exceptions.DecodingException;
import org.n52.kommonitor.importer.exceptions.ImportParameterException;
import org.n52.kommonitor.models.*;
import org.geotools.api.feature.simple.SimpleFeature;
import org.geotools.api.feature.simple.SimpleFeatureType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.lang.Error;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Converter for GeoJson datasets. Parses a GeoJson document as {@link org.geotools.feature.FeatureCollection}
 * and converts it into KomMonitor resources.
 *
 * @author <a href="mailto:s.drost@52north.org">Sebastian Drost</a>
 */
@Component
public class ShapeConverter extends AbstractConverter {
    private static final String NAME = "Shapefile (ZIP-Ordner mit .shp, .dbf, .prj)";
    private static final String DEFAULT_ENCODING = "ISO-8859-1";
    private static final String UTF8_ENCODING = "UTF-8";
    private static final String OTHER_ENCODING = "Other";
    private static final String PARAM_CRS = "CRS";
    private static final String PARAM_CRS_DESC = "Angabe des Koordinatenreferenzsystems als EPSG-Code (z.B. EPSG:4326)";

    @Value("${kommonitor.importer.archive.max-entries:100}")
    private int maxArchiveEntries = 100;
    @Value("${kommonitor.importer.archive.max-expansion-ratio:100}")
    private long maxExpansionRatio = 100;
    @Value("${kommonitor.importer.sources.restricted:false}")
    private boolean restrictedSources;

    private FeatureDecoder featureDecoder;

    @Autowired
    public ShapeConverter(FeatureDecoder featureDecoder) {
        this.featureDecoder = featureDecoder;
    }

    @Override
    public String initName() {
        return NAME;
    }

    @Override
    public Set<String> initSupportedMimeType() {
        Set<String> mimeTypes = new HashSet<>();
        mimeTypes.add("application/zip");
        return mimeTypes;
    }

    @Override
    public Set<String> initSupportedSchemas() {
        return null;
    }

    @Override
    public Set<String> initSupportedDatasources() {
        Set<String> types = new HashSet<>();
        types.add(DataSourceType.TypeEnum.FILE.getValue());
        types.add(DataSourceType.TypeEnum.HTTP.getValue());
        types.add(DataSourceType.TypeEnum.FTP.getValue());
        return types;
    }

    @Override
    public Set<String> initSupportedEncoding() {
        Set<String> encodings = new HashSet<>();
        encodings.add(DEFAULT_ENCODING);
        encodings.add(UTF8_ENCODING);
        encodings.add(OTHER_ENCODING);

        return encodings;
    }

    @Override
    public String getDefaultEncoding() {
        return DEFAULT_ENCODING;
    }

    @Override
    public Set<ConverterParameter> initConverterParameters() {
        Set<ConverterParameter> params = new HashSet<>();
        params.add(createCrsParameter());

        return params;
    }

    @Override
    public List<SpatialResource> convertSpatialResources(ConverterDefinitionType converterDefinition,
                                                         Dataset dataset,
                                                         SpatialResourcePropertyMappingType propertyMapping)
            throws ConverterException, ImportParameterException {
        InputStream input = getInputStream(converterDefinition, dataset);
        try {
            return convertSpatialResources(converterDefinition, input, propertyMapping);
        } catch (IOException ex) {
            throw new ConverterException("Error while parsing dataset.", ex);
        }
    }

    private List<SpatialResource> convertSpatialResources(ConverterDefinitionType converterDefinition,
                                                          InputStream dataset,
                                                          SpatialResourcePropertyMappingType propertyMapping)
            throws ImportParameterException, IOException {

        Optional<String> crsOpt = this.getParameterValue(PARAM_CRS, converterDefinition.getParameters());

        if (crsOpt.isEmpty()) {
            throw new ImportParameterException("Missing parameter: " + PARAM_CRS);
        }

        List<SpatialResource> spatialResources = new ArrayList<>();

        // UNZIP file
        Path tmpDir = unzipFolder(dataset);

        FeatureCollection<SimpleFeatureType, SimpleFeature> collection;
        try {
            collection = readFeatureCollection(tmpDir, converterDefinition, dataset);
        } catch (Throwable failure) {
            try {
                cleanupExtracted(tmpDir);
            } catch (IOException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }

        try (FeatureIterator<SimpleFeature> features = collection.features()) {
            while (features.hasNext()) {
                SimpleFeature simpleFeature = features.next();
                try {
                    spatialResources.add(featureDecoder
                            .withDateFormat(converterDefinition)
                            .decodeFeatureToSpatialResource(
                                    simpleFeature, propertyMapping, CRS.decode(crsOpt.get())));
                } catch (DecodingException ex) {
                    LOG.error(String.format("Decoding failed for feature %s", simpleFeature.getID()));
                    LOG.debug(String.format("Failed feature decoding attributes: %s", simpleFeature.getAttributes()));
                    featureDecoder.addMonitoringMessage(propertyMapping.getIdentifierProperty(), simpleFeature, ex.getMessage());
                } catch (Exception ex) {
                    throw new ImportParameterException(String.format("Invalid CRS parameter '%s'.", crsOpt.get()), ex);
                }
            }
        }
        finally {
            cleanupAfterConversion(tmpDir);
        }
        return spatialResources;
    }

    private String extractEncoding(File file) throws IOException {
        if (file.exists()) {
            try (Stream<String> s = Files.lines(file.toPath())) {
                Optional<String> encodingOpt = s.findFirst();
                return encodingOpt.orElse(null);
            }
        } else {
            return null;
        }
    }

    /** Extracts bounded, relative archive entries into a new private temporary directory. */
    public Path unzipFolder(InputStream dataset) throws IOException {
        Path directory = Files.createTempDirectory("tmpDirShapeImport_");
        boolean limited = restrictedSources || AnalysisBudget.active();
        try (ZipInputStream zip = new ZipInputStream(dataset)) {
            int entries = 0;
            ZipEntry entry;
            byte[] buffer = new byte[8192];
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > maxArchiveEntries && limited) {
                    throw new IOException("Archive entry limit exceeded.");
                }
                Path target = zipSlipProtect(entry, directory);
                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                }
                long entryBytes = 0;
                try (OutputStream output = entry.isDirectory()
                        ? OutputStream.nullOutputStream()
                        : Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
                    int count;
                    while ((count = zip.read(buffer)) != -1) {
                        entryBytes += count;
                        AnalysisBudget.check();
                        output.write(buffer, 0, count);
                    }
                }
                long compressed = entry.getCompressedSize();
                if (limited && compressed >= 0 && entryBytes > maxExpansionRatio * Math.max(1L, compressed)) {
                    throw new IOException("Archive expansion ratio limit exceeded.");
                }
                zip.closeEntry();
            }
            // Keep the established converter filenames for existing single-set imports.
            try (Stream<Path> paths = Files.list(directory)) {
                for (Path file : paths.filter(Files::isRegularFile).toList()) {
                    String name = file.getFileName().toString();
                    int dot = name.lastIndexOf('.');
                    if (dot >= 0
                            && Set.of(".shp", ".prj", ".dbf", ".cpg", ".shx").contains(name.substring(dot))) {
                        Path target = directory.resolve("input" + name.substring(dot));
                        if (!file.equals(target)) {
                            Files.move(file, target);
                        }
                    }
                }
            }
            return directory;
        } catch (IOException | RuntimeException failure) {
            try {
                cleanupExtracted(directory);
            } catch (IOException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    public Path zipSlipProtect(ZipEntry zipEntry, Path targetDir) throws IOException {
        String name = zipEntry.getName().replace('\\', '/');
        Path target = targetDir.resolve(name).normalize();
        if (name.indexOf(':') >= 0 || !target.startsWith(targetDir) || target.equals(targetDir)) {
            throw new IOException("Invalid archive entry path.");
        }
        return target;
    }

    /** Deletes only an extraction directory produced by this converter, without following links. */
    private void cleanupAfterConversion(Path directory) {
        try {
            cleanupExtracted(directory);
        } catch (IOException | RuntimeException e) {
            LOG.warn("Temp directory {} could not be deleted.", directory, e);
        }
    }

    public void cleanupExtracted(Path directory) throws IOException {
        if (directory == null || !directory.getFileName().toString().startsWith("tmpDirShapeImport_")) {
            throw new IOException("Invalid extraction directory.");
        }
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(directory)) {
            for (Path item : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(item);
            }
        } catch (UncheckedIOException failure) {
            throw failure.getCause();
        }
    }

    @Override
    public List<IndicatorValue> convertIndicators(ConverterDefinitionType converterDefinition,
                                                  Dataset dataset,
                                                  IndicatorPropertyMappingType propertyMapping)
            throws ConverterException, ImportParameterException {
        InputStream input = getInputStream(converterDefinition, dataset);
        try {
            return convertIndicators(converterDefinition, input, propertyMapping, null);
        } catch (IOException ex) {
            throw new ConverterException("Error while parsing dataset.", ex);
        }
    }

    @Override
    public List<IndicatorValue> convertIndicators(ConverterDefinitionType converterDefinition, Dataset dataset, IndicatorPropertyMappingType propertyMapping, List<AggregationType> aggregationDefinitions) throws ConverterException, ImportParameterException {
        InputStream input = getInputStream(converterDefinition, dataset);
        try {
            return convertIndicators(converterDefinition, input, propertyMapping, aggregationDefinitions);
        } catch (IOException ex) {
            throw new ConverterException("Error while parsing dataset.", ex);
        }
    }

    private List<IndicatorValue> convertIndicators(ConverterDefinitionType converterDefinition,
                                                   InputStream dataset,
                                                   IndicatorPropertyMappingType propertyMapping,
                                                   List<AggregationType> aggregationDefinitions)
            throws IOException {
        List<IndicatorValue> indicatorValueList = new ArrayList<>();

        // UNZIP file
        Path tmpDir = unzipFolder(dataset);

        FeatureCollection<SimpleFeatureType, SimpleFeature> collection;
        try {
            collection = readFeatureCollection(tmpDir, converterDefinition, dataset);
        } catch (Throwable failure) {
            try {
                cleanupExtracted(tmpDir);
            } catch (IOException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }

        try (FeatureIterator<SimpleFeature> features = collection.features()) {
            while (features.hasNext()) {
                SimpleFeature simpleFeature = features.next();
                try {
                    indicatorValueList.add(featureDecoder
                            .withDateFormat(converterDefinition)
                            .decodeFeatureToIndicatorValue(simpleFeature, propertyMapping, aggregationDefinitions));
                } catch (DecodingException ex) {
                    LOG.error(String.format("Decoding failed for feature %s", simpleFeature.getID()));
                    LOG.debug(String.format("Failed feature decoding attributes: %s", simpleFeature.getAttributes()));
                    featureDecoder.addMonitoringMessage(propertyMapping.getSpatialReferenceKeyProperty(), simpleFeature, ex.getMessage());
                }
            }
        } finally {
            cleanupAfterConversion(tmpDir);
        }
        // Due to the GeoTools decoding issues, the grouping of Features with same ID but different timestamps
        // can't be performed by the FeatureDecoder. Therefore, the grouping has to be done for IndicatorValues
        // in the following.
        if (propertyMapping.getTimeseriesMappings().size() == 1) {
            indicatorValueList = groupIndicatorValues(indicatorValueList);
        }

        return indicatorValueList;
    }

    private FeatureCollection<SimpleFeatureType, SimpleFeature> readFeatureCollection(Path tmpDir,
                                                                                      ConverterDefinitionType converterDefinition,
                                                                                      InputStream dataset) throws IOException {

        String encoding;
        if (converterDefinition.getEncodingMethod() == null ||
                converterDefinition.getEncodingMethod().equals(ConverterDefinitionType.EncodingMethodEnum.AUTO)) {
            LOG.debug("Use '{}' as encoding detection strategy. Trying to read the encoding from Shape Code Page File.", ConverterDefinitionType.EncodingMethodEnum.AUTO);
            String shpEncoding = extractEncoding(new File(tmpDir + "/input.cpg"));
            if (shpEncoding != null && !shpEncoding.isEmpty()) {
                encoding = shpEncoding;
                LOG.debug("Detected '{}' as encoding for dataset.", encoding);
            } else {
                encoding = getDefaultEncoding();
                LOG.debug("No encoding in Shape Code Page File. Use default encoding '{}' instead.", encoding);
            }
        } else {
            if (converterDefinition.getEncoding() == null || converterDefinition.getEncoding().isEmpty()) {
                LOG.debug("Encoding detection strategy is 'manual', but no encoding has been provided. Will use " +
                        "default encoding '{}' for dataset.", getDefaultEncoding());
                encoding = getDefaultEncoding();
            } else {
                encoding = converterDefinition.getEncoding();
            }
        }

        File file = new File(tmpDir + "/input.shp");
        Map<String, Object> map = new HashMap<>();
        map.put("url", file.toURI().toURL());
        map.put("charset", encoding);

        DataStore dataStore = DataStoreFinder.getDataStore(map);
        String typeName = dataStore.getTypeNames()[0];

        FeatureSource<SimpleFeatureType, SimpleFeature> source =
                dataStore.getFeatureSource(typeName);

        return source.getFeatures();
    }

    private ConverterParameter createCrsParameter() {
        return new ConverterParameter(PARAM_CRS, PARAM_CRS_DESC, ConverterParameter.ParameterTypeValues.STRING, true);
    }

    /** Detached source features for analysis, using the same protected archive extraction and DBF reader. */
    public SimpleFeatureCollection inspectSource(
            ConverterDefinitionType definition, Dataset dataset)
            throws IOException, ConverterException {
        byte[] bytes;
        try (InputStream input = getInputStream(definition, dataset)) {
            bytes = input.readAllBytes();
        }
        Path directory;
        try (InputStream input = new ByteArrayInputStream(bytes)) {
            directory = unzipFolder(input);
        }
        DataStore store = null;
        try {
            // All archive safety checks run once in unzipFolder, identically to final imports.
            for (String extension : List.of(".shp", ".dbf")) {
                if (!Files.isRegularFile(directory.resolve("input" + extension))) {
                    throw new AnalysisRejectedException(
                            "Required shapefile component " + extension
                                    + " is missing. Exactly one flat file set is required. Import without analysis instead.");
                }
            }
            String encoding = definition.getEncodingMethod() == ConverterDefinitionType.EncodingMethodEnum.MANUAL
                    ? definition.getEncoding()
                    : extractEncoding(directory.resolve("input.cpg").toFile());
            if (encoding == null || encoding.isBlank()) {
                encoding = getDefaultEncoding();
            }
            Map<String, Object> parameters = new HashMap<>();
            parameters.put("url", directory.resolve("input.shp").toUri().toURL());
            parameters.put("charset", encoding);
            store = DataStoreFinder.getDataStore(parameters);
            if (store == null) {
                throw new IOException("Shapefile reader unavailable.");
            }
            SimpleFeatureSource source = store.getFeatureSource(store.getTypeNames()[0]);
            DefaultFeatureCollection result =
                    new DefaultFeatureCollection(null, source.getSchema());
            try (SimpleFeatureIterator iterator = source.getFeatures().features()) {
                while (iterator.hasNext()) {
                    AnalysisBudget.check();
                    result.add(SimpleFeatureBuilder.copy(iterator.next()));
                }
            }
            return result;
        } finally {
            if (store != null) {
                store.dispose();
            }
            cleanupExtracted(directory);
        }
    }

}
