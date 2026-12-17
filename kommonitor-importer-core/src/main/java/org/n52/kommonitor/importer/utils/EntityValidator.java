package org.n52.kommonitor.importer.utils;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.n52.kommonitor.importer.entities.IndicatorValue;
import org.n52.kommonitor.importer.entities.SpatialResource;
import org.n52.kommonitor.importer.entities.TimeseriesValue;
import org.n52.kommonitor.importer.exceptions.ImportParameterException;
import org.n52.kommonitor.models.AggregationType;
import org.n52.kommonitor.models.IndicatorPUTInputType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Helper class to validate the consistency of entity properties
 *
 * @author <a href="mailto:s.drost@52north.org">Sebastian Drost</a>
 */
@Component
public class EntityValidator {

    private static final Logger LOG = LoggerFactory.getLogger(EntityValidator.class);

    /** Prevent ambiguous definitions before the existing key-indexed aggregation engine runs. */
    public static void validateAggregations(
            String indicatorId, String sourceSpatialUnit, List<AggregationType> definitions)
            throws ImportParameterException {
        validateAggregations(indicatorId, sourceSpatialUnit, definitions, true);
    }

    /** Preview receives the source ID and target names; compare identities after resolution. */
    public static void validateAggregations(
            String indicatorId, String sourceSpatialUnit, List<AggregationType> definitions, boolean compareSource)
            throws ImportParameterException {
        if (definitions == null || definitions.isEmpty()) {
            return;
        }
        if (indicatorId == null || indicatorId.isBlank() || sourceSpatialUnit == null || sourceSpatialUnit.isBlank()) {
            throw new ImportParameterException(
                    "Aggregation requires an existing indicator and its source spatial unit.");
        }
        Set<String> units = new HashSet<>(), keys = new HashSet<>();
        for (AggregationType definition : definitions) {
            if (definition == null
                    || definition.getAggregateFunction() == null
                    || definition.getIndicatorPutBody() == null
                    || definition.getSpatialReferenceKeyProperty() == null
                    || definition.getSpatialReferenceKeyProperty().isBlank()) {
                throw new ImportParameterException(
                        "Incomplete aggregation definition: function, target body and source key are required.");
            }
            IndicatorPUTInputType body = definition.getIndicatorPutBody();
            String unit = body.getApplicableSpatialUnit();
            if (unit == null
                    || unit.isBlank()
                    || body.getPermissions() == null
                    || body.getOwnerId() == null
                    || body.getOwnerId().isBlank()
                    || body.getIsPublic() == null
                    || body.getIndicatorValues() == null) {
                throw new ImportParameterException("Incomplete aggregation target metadata.");
            }
            if ((compareSource && unit.equals(sourceSpatialUnit)) || !units.add(unit)) {
                throw new ImportParameterException(
                        "Aggregation target must be unique and differ from the source spatial unit: " + unit);
            }
            if (!keys.add(definition.getSpatialReferenceKeyProperty())) {
                throw new ImportParameterException(
                        "Duplicate aggregation source key: " + definition.getSpatialReferenceKeyProperty());
            }
        }
    }

    /**
     * Checks if a {@link SpatialResource} is valid
     *
     * @param entity the entity to check validity for
     * @return true if the validation check was succesful
     */
    public boolean isValid(SpatialResource entity) {
        if (entity.getId() == null || entity.getId().isEmpty()) {
            LOG.warn("Missing ID property for SpatialResource: {}", entity);
            return false;
        }
        if (entity.getName() == null || entity.getName().isEmpty()) {
            LOG.warn("Missing NAME property for SpatialResource: {}", entity);
            return false;
        }
        if (entity.getGeom() == null || entity.getGeom().isEmpty()) {
            LOG.warn("Missing GEOM property for SpatialResource: {}", entity);
            return false;
        }
        return true;
    }

    /**
     * Checks if a {@link IndicatorValue} is valid
     *
     * @param entity the entity to check validity for
     * @return true if the validation check was succesful
     */
    public boolean isValid(IndicatorValue entity, boolean allowMissingIndicator) {
        if (entity.getSpatialReferenceKey() == null || entity.getSpatialReferenceKey().isEmpty()) {
            LOG.warn("Missing SpatialReferenceKey property for Indicator: {}", entity);
            return false;
        }
        if (entity.getTimeSeriesValueList() == null || entity.getTimeSeriesValueList().isEmpty()) {
            LOG.warn("No TimeSeriesValues for Indicator: {}", entity);
            return false;
        }
        boolean isValid = true;
        for (TimeseriesValue<?> t : entity.getTimeSeriesValueList()) {
            if (!isValid(t, allowMissingIndicator)) {
                isValid = false;
                LOG.warn("No valid TimeSeriesValue for Indicator: {}", t);
            }
        }
        return isValid;
    }

    /**
     * Checks if a {@link TimeseriesValue} is valid
     *
     * @param entity the entity to check validity for
     * @return true if the validation check was succesful
     */
    public boolean isValid(TimeseriesValue<?> entity, boolean allowMissingIndicator) {
        if (entity.getValue() == null) {
            if (allowMissingIndicator)
                return true;
            else
                return false;
        } else {
            if (entity.getValue() instanceof Float f && Float.isNaN(f) && !allowMissingIndicator) {
                return false;
            }
            if (entity.getTimestamp() == null) {
                return false;
            }
        }
        return true;
    }

}
