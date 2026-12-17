package org.n52.kommonitor.importer.api.handler;

import jakarta.validation.constraints.NotNull;

import org.n52.kommonitor.datamanagement.api.client.IndicatorsApi;
import org.n52.kommonitor.importer.api.encoder.IndicatorEncoder;
import org.n52.kommonitor.importer.calculator.IndicatorCalculator;
import org.n52.kommonitor.importer.converter.AbstractConverter;
import org.n52.kommonitor.importer.decoder.DecoderConfig;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.entities.IndicatorValue;
import org.n52.kommonitor.importer.exceptions.ConverterException;
import org.n52.kommonitor.importer.exceptions.ImportParameterException;
import org.n52.kommonitor.importer.utils.EntityValidator;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * @author <a href="mailto:s.drost@52north.org">Sebastian Drost</a>
 */
@Component
public class IndicatorUpdateHandler extends AbstractRequestHandler<UpdateIndicatorPOSTInputType> {

    private final static Logger LOG = LoggerFactory.getLogger(IndicatorUpdateHandler.class);

    @Autowired
    private IndicatorEncoder encoder;

    @Autowired
    private IndicatorsApi apiClient;

    @Autowired
    private IndicatorCalculator indicatorCalculator;

    @Autowired
    private ImportMonitor monitor;

    @Autowired
    private DecoderConfig decoderConfig;

    public boolean supports(Object requestType) {
        return requestType instanceof UpdateIndicatorPOSTInputType;
    }

    @Override
    protected ImportResponseType handleRequestForType(UpdateIndicatorPOSTInputType requestResourceType,
                                                      AbstractConverter converter,
                                                      ConverterDefinitionType converterDefinition, Dataset<?> dataset)
            throws ConverterException, ImportParameterException, RestClientException {
        LOG.info("Converting dataset with converter: {}", converter.getName());
        LOG.debug("Converter definition: {}", converterDefinition);
        EntityValidator.validateAggregations(
                requestResourceType.getIndicatorId(),
                requestResourceType.getIndicatorPutBody() == null
                        ? null
                        : requestResourceType.getIndicatorPutBody().getApplicableSpatialUnit(),
                requestResourceType.getAggregations());

        ClassificationTypeEnum classificationType = this.getClassificationType(requestResourceType.getIndicatorId());
        if (classificationType == null) {
            LOG.warn("Indicator '{}' has no classification type defined. Assuming default '{}'.",
                    requestResourceType.getIndicatorId(), decoderConfig.getClassificationType());
            classificationType = decoderConfig.getClassificationType();
        } else {
            decoderConfig.setClassificationType(classificationType);
        }

        List<IndicatorValue> indicatorValues;
        if (classificationType.equals(ClassificationTypeEnum.QUANTITATIVE)
                && requestResourceType.getAggregations() != null
                && !requestResourceType.getAggregations().isEmpty()) {
            indicatorValues = converter.convertIndicators(
                    converterDefinition,
                    dataset,
                    requestResourceType.getPropertyMapping(),
                    requestResourceType.getAggregations());
        } else {
            indicatorValues = converter.convertIndicators(
                    converterDefinition,
                    dataset,
                    requestResourceType.getPropertyMapping());
        }

        List<IndicatorValue> validIndicators = indicatorValues.stream()
                .filter(s -> validator.isValid(s, requestResourceType.getPropertyMapping().getKeepMissingOrNullValueIndicator()))
                .collect(Collectors.toList());
        if (validIndicators.isEmpty()) {
            throw new ConverterException("No valid Indicator could be parsed from the specified data source");
        }

        Map<String, List<IndicatorValue>> aggregatedIndicators = new HashMap<>();
        Map<String, String> keyPropSpatialUnitMap = new HashMap<>();

        if (classificationType.equals(ClassificationTypeEnum.QUANTITATIVE)
                && requestResourceType.getAggregations() != null
                && !requestResourceType.getAggregations().isEmpty()) {
            requestResourceType.getAggregations().forEach(a -> {
                String spatialRefKeyProp = a.getSpatialReferenceKeyProperty();
                keyPropSpatialUnitMap.put(spatialRefKeyProp, a.getIndicatorPutBody().getApplicableSpatialUnit());
                List<IndicatorValue> aggregation = null;
                try {
                    aggregation = indicatorCalculator.aggregate(validIndicators, a.getAggregateFunction(), a.getSpatialReferenceKeyProperty());
                    if (aggregation != null && !aggregation.isEmpty()) {
                        aggregatedIndicators.put(spatialRefKeyProp, aggregation);
                    } else {
                        LOG.info("No aggregated values for spatial unit with reference property '{}'.", a.getSpatialReferenceKeyProperty());
                        monitor.addFailedAggregation(
                                a.getIndicatorPutBody().getApplicableSpatialUnit(),
                                String.format("No aggregated values for spatial unit with reference property '%s'.", a.getSpatialReferenceKeyProperty())
                        );
                    }

                } catch (ImportParameterException e) {
                    LOG.error("Can not calculate aggregation for spatial unit with reference key property '{}'." +
                            " Aggregate function '{}' is not supported.", spatialRefKeyProp, a.getAggregateFunction());
                    monitor.addFailedAggregation(a.getIndicatorPutBody().getApplicableSpatialUnit(), e.getMessage());
                }
            });
        }

        ImportResponseType importResponse;

        if (!requestResourceType.getDryRun()) {
            importResponse = postUpdateIndicatorRequest(requestResourceType, validIndicators);
            if (!aggregatedIndicators.isEmpty()) {
                requestResourceType.getAggregations().forEach( a-> {
                    if (aggregatedIndicators.containsKey(a.getSpatialReferenceKeyProperty())) {
                        LOG.info("Import aggregated indicators for spatial unit '{}'.", a.getIndicatorPutBody().getApplicableSpatialUnit());
                        IndicatorPUTInputType indicatorPutBody = encoder.encode(a.getIndicatorPutBody(), aggregatedIndicators.get(a.getSpatialReferenceKeyProperty()));
                        try {
                            postUpdateIndicatorRequest(indicatorPutBody, requestResourceType.getIndicatorId());

                        } catch (RestClientException ex) {
                            monitor.addFailedAggregation(a.getIndicatorPutBody().getApplicableSpatialUnit(), ex.getMessage());
                            aggregatedIndicators.remove(a.getSpatialReferenceKeyProperty());
                        }
                    } else {
                        LOG.error("No aggregation available for spatial unit '{}' with property key '{}'",
                                a.getIndicatorPutBody().getApplicableSpatialUnit(),
                                a.getSpatialReferenceKeyProperty());
                    }
                });
            }
        } else {
            importResponse = new ImportResponseType();
        }

        List<String> convertedResourceIds = validIndicators.stream()
                .map(IndicatorValue::getSpatialReferenceKey)
                .collect(Collectors.toList());
        importResponse.setImportedFeatures(convertedResourceIds);

        List<ImportedAggregationsType> importedAggregations = new ArrayList<>();
        aggregatedIndicators.forEach((k, v) -> {
            importedAggregations.add(
                    new ImportedAggregationsType(
                            keyPropSpatialUnitMap.get(k),
                            v.stream()
                                    .map(IndicatorValue::getSpatialReferenceKey)
                                    .collect(Collectors.toList())
                    )
            );
        });
        importResponse.setImportedAggregations(importedAggregations);
        
        return importResponse;
    }

    private ImportResponseType postUpdateIndicatorRequest(UpdateIndicatorPOSTInputType requestResourceType, List<IndicatorValue> validIndicators) {
        IndicatorPUTInputType indicatorPutInput = encoder.encode(requestResourceType, validIndicators);
        return postUpdateIndicatorRequest(indicatorPutInput, requestResourceType.getIndicatorId());
    }

    private ImportResponseType postUpdateIndicatorRequest(IndicatorPUTInputType indicatorPutInput, String indicatorId) {
        LOG.info("Perform 'updateIndicator' request for Indicator: {}", indicatorId);
        LOG.debug("'updateIndicator' request PUT body: {}", indicatorPutInput);
        ResponseEntity<Void> response = apiClient.updateIndicatorAsBodyWithHttpInfo(indicatorId, indicatorPutInput);
        String location = response.getHeaders().getFirst(LOCATION_HEADER_KEY);
        LOG.info("Successfully executed 'updateIndicator' request. Updated Indicators: {}", location);

        ImportResponseType importResponse = new ImportResponseType();
        importResponse.setUri(location);
        return importResponse;
    }

    private ClassificationTypeEnum getClassificationType(String indicatorId) {
        LOG.debug("Perform request for Indicator: {}", indicatorId);
        ResponseEntity<IndicatorOverviewType> response = apiClient.getIndicatorByIdWithHttpInfo(indicatorId);
        IndicatorOverviewType indicator = response.getBody();
        if (indicator != null && indicator.getDefaultClassificationMapping() != null) {
            return indicator.getDefaultClassificationMapping().getClassificationType();
        } else {
            return null;
        }
    }
}
