package org.n52.kommonitor.importer.converter;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Set;

import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.entities.IndicatorValue;
import org.n52.kommonitor.importer.entities.SpatialResource;
import org.n52.kommonitor.importer.exceptions.ConverterException;
import org.n52.kommonitor.importer.exceptions.ImportParameterException;
import org.n52.kommonitor.models.AggregationType;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.DataSourceType;
import org.n52.kommonitor.models.IndicatorPropertyMappingType;
import org.n52.kommonitor.models.SpatialResourcePropertyMappingType;
import org.springframework.stereotype.Component;

/** Flat JSON indicators reuse the table feature adapter and all decoder/null/aggregation rules. */
@Component
public class JsonObjectArrayIndicatorConverter extends AbstractConverter {

    public static final String NAME = "JSON-Object-Array-Indicator";
    private final FeatureDecoder decoder;

    public JsonObjectArrayIndicatorConverter(FeatureDecoder decoder) {
        this.decoder = decoder;
    }

    @Override
    public String initName() {
        return NAME;
    }

    @Override
    public Set<String> initSupportedMimeType() {
        return Set.of("application/json");
    }

    @Override
    public Set<String> initSupportedSchemas() {
        return null;
    }

    @Override
    public Set<String> initSupportedEncoding() {
        return Set.of("UTF-8");
    }

    @Override
    public Set<String> initSupportedDatasources() {
        return Set.of(DataSourceType.TypeEnum.FILE.getValue(), DataSourceType.TypeEnum.HTTP.getValue());
    }

    @Override
    public String getDefaultEncoding() {
        return "UTF-8";
    }

    @Override
    public Set<ConverterParameter> initConverterParameters() {
        return Set.of();
    }

    @Override
    public List<SpatialResource> convertSpatialResources(
            ConverterDefinitionType definition, Dataset dataset, SpatialResourcePropertyMappingType mapping)
            throws ImportParameterException {
        throw new ImportParameterException("JSON object arrays support indicator values only.");
    }

    @Override
    public List<IndicatorValue> convertIndicators(
            ConverterDefinitionType definition, Dataset dataset, IndicatorPropertyMappingType mapping)
            throws ConverterException, ImportParameterException {
        return convertIndicators(definition, dataset, mapping, null);
    }

    @Override
    public List<IndicatorValue> convertIndicators(
            ConverterDefinitionType definition,
            Dataset dataset,
            IndicatorPropertyMappingType mapping,
            List<AggregationType> aggregations)
            throws ConverterException, ImportParameterException {
        try (InputStream input = getInputStream(definition, dataset)) {
            return decoder.withDateFormat(definition)
                    .decodeFeatureCollectionToIndicatorValues(
                            JsonObjectArrayParser.parse(input).features(), mapping, aggregations);
        } catch (IOException invalid) {
            throw new ConverterException("Invalid flat JSON object array: " + invalid.getMessage(), invalid);
        }
    }
}
