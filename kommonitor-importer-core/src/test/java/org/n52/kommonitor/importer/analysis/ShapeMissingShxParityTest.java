package org.n52.kommonitor.importer.analysis;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.n52.kommonitor.importer.converter.ConverterRepository;
import org.n52.kommonitor.importer.converter.ShapeConverter;
import org.n52.kommonitor.importer.decoder.FeatureDecoder;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.entities.SpatialResource;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.ConverterDefinitionType;
import org.n52.kommonitor.models.ParameterValueType;
import org.n52.kommonitor.models.SpatialResourcePropertyMappingType;

public class ShapeMissingShxParityTest {

    @Test
    @DisplayName("Test shape readable by final converter is also analyzable without SHX")
    void testShapeReadableByFinalConverterIsAlsoAnalyzableWithoutShx() throws Exception {
        GeometryHelper geometry = new GeometryHelper();
        geometry.afterPropertiesSet();
        ShapeConverter converter = new ShapeConverter(new FeatureDecoder(geometry, new ImportMonitor()));
        converter.afterPropertiesSet();
        ConverterDefinitionType definition = new ConverterDefinitionType()
                .name(converter.getName())
                .mimeType("application/zip")
                .encoding("UTF-8")
                .parameters(new ArrayList<>(
                        List.of(new ParameterValueType().name("CRS").value("EPSG:25832"))));
        byte[] source = getClass()
                .getResourceAsStream("/shape-missing-shx.zip")
                .readAllBytes();
        SpatialResourcePropertyMappingType mapping = new SpatialResourcePropertyMappingType()
                .identifierProperty("gebiet")
                .nameProperty("name")
                .keepAttributes(false)
                .keepMissingOrNullValueAttributes(false);
        List<SpatialResource> values =
                converter.convertSpatialResources(definition, new Dataset<>(new ByteArrayInputStream(source)), mapping);
        Assertions.assertFalse(values.isEmpty());
        ConverterRepository repository = mock(ConverterRepository.class);
        when(repository.getConverter(converter.getName())).thenReturn(Optional.of(converter));
        try (AnalysisModels.Document document = new SourceInspector(repository).inspect(source, definition)) {
            Assertions.assertEquals(values.size(), document.structures.get(0).rowCount());
        }
    }
}
