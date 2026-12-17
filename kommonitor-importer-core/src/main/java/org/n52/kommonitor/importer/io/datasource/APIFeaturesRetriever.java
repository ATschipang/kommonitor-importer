package org.n52.kommonitor.importer.io.datasource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.core5.net.URIBuilder;
import org.geotools.api.feature.simple.SimpleFeature;
import org.geotools.feature.DefaultFeatureCollection;
import org.geotools.geojson.feature.FeatureJSON;
import org.geotools.geometry.jts.ReferencedEnvelope;
import org.locationtech.jts.geom.Geometry;
import org.n52.kommonitor.datamanagement.api.client.SpatialUnitsApi;
import org.n52.kommonitor.importer.analysis.AnalysisBudget;
import org.n52.kommonitor.importer.entities.Dataset;
import org.n52.kommonitor.importer.exceptions.DataSourceRetrieverException;
import org.n52.kommonitor.importer.exceptions.ImportParameterException;
import org.n52.kommonitor.importer.exceptions.WebSourceFetchException;
import org.n52.kommonitor.importer.io.http.HttpHelper;
import org.n52.kommonitor.importer.io.http.HttpSourcePolicy;
import org.n52.kommonitor.importer.utils.GeometryHelper;
import org.n52.kommonitor.importer.utils.ImportMonitor;
import org.n52.kommonitor.models.DataSourceDefinitionType;
import org.n52.kommonitor.models.DataSourceType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.annotation.JsonProperty;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import jakarta.annotation.PostConstruct;

import java.net.URI;

/**
 * Retriever for remote datasets that can be requested with a HTTP GET.
 *
 * @author <a href="mailto:s.drost@52north.org">Sebastian Drost</a>
 */
@Component
public class APIFeaturesRetriever extends AbstractDataSourceRetriever<InputStream> {

    private static final Logger LOG = LoggerFactory.getLogger(APIFeaturesRetriever.class);

    private static final String TYPE = DataSourceType.TypeEnum.OGCAPI_FEATURES.getValue();
    private static final String PARAM_URL = "url";
    private static final String PARAM_BBOX = "bbox";
    private static final String PARAM_BBOX_TYPE = "bboxType";
    private static final String PARAM_CUSTOM_FILTER = "filter";
    private static final String PARAM_URL_DESC = "An URL that references a OGC API - Features dataset. " +
            "The dataset will be retrieved with HTTP GET requests for that URL.";
    private static final String PARAM_BBOX_DESC = "A bounding box for this dataset. Either a comma-seperated list of " +
            "four coordinates (bboxType=='literal'), or uuid of spatialUnit used as reference (bboxType=='ref')";

    private static final String PARAM_BBOX_TYPE_DESC = "type of the supplied bbox. Either 'ref' if a reference " +
            "spatialUnit is used, or 'literal' of the bbox is provided verbatim.";
    private static final String PARAM_CUSTOM_FILTER_DESC = "Additional custom filter conditions. " +
            "Availability in the remote API is not validated and must be checked beforehand!";

    private static final Pattern FILTER_PATTERN = Pattern.compile("[\\w\\.]*=[\\w\\.]*");
    private final ObjectMapper mapper;
    private final FeatureJSON featureJSON;
    @Autowired
    private SpatialUnitsApi apiClient;

    @Autowired
    private ImportMonitor monitor;

    @Autowired(required = false)
    private HttpHelper httpHelper;

    @Autowired(required = false)
    private HttpSourcePolicy sourcePolicy = new HttpSourcePolicy();

    public APIFeaturesRetriever() {
        mapper = JsonMapper.builder()
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
        featureJSON = new FeatureJSON();
    }

    @PostConstruct
    public void postConstruct() throws IOException {
        if (httpHelper == null) {
            httpHelper = HttpHelper.getBasicHttpHelper();
        }
    }

    public APIFeaturesRetriever(HttpHelper httpHelper) throws IOException {
        mapper = JsonMapper.builder()
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
        featureJSON = new FeatureJSON();
        this.httpHelper = httpHelper;
    }

    @Override
    protected String initType() {
        return TYPE;
    }

    @Override
    protected Set<DataSourceParameter> initSupportedParameters() {
        Set<DataSourceParameter> parameters = new HashSet<>();
        parameters.add(new DataSourceParameter(PARAM_BBOX, PARAM_BBOX_DESC, DataSourceParameter.ParameterTypeValues.STRING));
        parameters.add(new DataSourceParameter(PARAM_BBOX_TYPE, PARAM_BBOX_TYPE_DESC, DataSourceParameter.ParameterTypeValues.STRING));
        parameters.add(new DataSourceParameter(PARAM_CUSTOM_FILTER, PARAM_CUSTOM_FILTER_DESC, DataSourceParameter.ParameterTypeValues.STRING, false));
        parameters.add(new DataSourceParameter(PARAM_URL, PARAM_URL_DESC, DataSourceParameter.ParameterTypeValues.STRING));
        return parameters;
    }

    @Override
    public Dataset<InputStream> retrieveDataset(DataSourceDefinitionType datasource) throws DataSourceRetrieverException, ImportParameterException {
        String collection = required(datasource, PARAM_URL);
        String url = collectionItemsUrl(collection);

        String bboxType = required(datasource, PARAM_BBOX_TYPE);
        if (!Set.of("ref", "literal").contains(bboxType)) {
            throw new ImportParameterException("bboxType must be ref or literal.");
        }

        String bboxValue = required(datasource, PARAM_BBOX);
        if (bboxType.equals("literal")) {
            validateLiteralBbox(bboxValue);
        }

        String filter = this.getParameterValue(PARAM_CUSTOM_FILTER, datasource.getParameters())
                .orElse(null);

        HttpGet request = null;
        try {
            ArrayList<FeatureCollection.Feature> features = new ArrayList<>();

            String bbox;
            Geometry referenceGeometry;

            // Get spatialUnit by reference
            if (bboxType.equals("ref")) {

                // Get spatialUnit from data-management
                try {
                    byte[] response = apiClient.getAllSpatialUnitFeaturesById(bboxValue, "original");
                    if (response == null) {
                        throw new IOException("Missing reference features.");
                    }
                    DefaultFeatureCollection featureCollection = (DefaultFeatureCollection)
                            featureJSON.readFeatureCollection(new ByteArrayInputStream(response));
                    if (featureCollection.isEmpty()) {
                        throw new IOException("Empty reference features.");
                    }
                    ReferencedEnvelope envelope = featureCollection.getBounds();
                    bbox = String.format(
                            Locale.US,
                            "%s,%s,%s,%s",
                            envelope.getMinX(),
                            envelope.getMinY(),
                            envelope.getMaxX(),
                            envelope.getMaxY());
                    validateLiteralBbox(bbox);
                    referenceGeometry = GeometryHelper.combineGeometries(featureCollection);
                    if (referenceGeometry == null || referenceGeometry.isEmpty() || !referenceGeometry.isValid()) {
                        throw new IOException("Invalid reference geometry.");
                    }
                } catch (IOException | RuntimeException invalid) {
                    throw new ImportParameterException(
                            "Reference bbox is unavailable or has no valid CRS84 geometry.", invalid);
                }
            } else {
                bbox = bboxValue;
                referenceGeometry = null;
            }
            URIBuilder builder = new URIBuilder(url);
            builder.setParameter("limit", "200")
                    // .setParameter("crs", "http://www.opengis.net/def/crs/OGC/1.3/CRS84")
                    .setParameter("f", "json")
                    .setParameter("bbox", bbox);

            if (filter != null) {
                Matcher matcher = FILTER_PATTERN.matcher(filter);
                while (matcher.find()) {
                    String filterExpr = matcher.group();
                    String[] split = filterExpr.split("=");
                    builder.addParameter(split[0], split[1]);
                }
            }
            request = new HttpGet(builder.build());

            boolean hasNextPage = false;
            HttpSourcePolicy.RequestBudget budget = sourcePolicy.newBudget();
            Set<URI> visited = new HashSet<>();
            do {
                budget.nextPage();
                if (!visited.add(request.getUri().normalize())) {
                    throw new IOException("Source paging cycle detected.");
                }
                byte[] response;
                try {
                    response = httpHelper.executeHttpGetRequest(request, budget);
                } catch (IOException ex) {
                    LOG.debug("Failed retrieving OGC API source.", ex);
                    throw new WebSourceFetchException("Failed retrieving OGC API source.", ex);
                }

                // Due to GeoTools decoding issues with additional properties such as links, and issues with inconsistent
                // schemas of enclosed features we use jackson parsing first
                FeatureCollection featureAPIResponse = mapper.readValue(response, FeatureCollection.class);

                Iterator<FeatureCollection.Feature> featureIterator = featureAPIResponse.features.stream().iterator();
                while (featureIterator.hasNext()) {
                    AnalysisBudget.check();
                    FeatureCollection.Feature feature = featureIterator.next();
                    SimpleFeature simpleFeature = featureJSON.readFeature(mapper.writeValueAsString(feature));

                    if (simpleFeature.getDefaultGeometry() == null) {
                        LOG.error("filtered out feature - no geometry present : {}", feature);
                        continue;
                    }

                    if (GeometryHelper.spatiallyIntersects((Geometry) simpleFeature.getDefaultGeometry(), referenceGeometry)) {
                        features.add(feature);
                    } else {
                        LOG.debug("filtered out feature - geometry does no intersect: {}", feature);
                    }
                }

                // Do again if we have a nextLink
                if (featureAPIResponse.hasNextLink()) {
                    hasNextPage = true;
                    request = new HttpGet(request.getUri()
                            .resolve(featureAPIResponse.getNextLink().href()));
                } else {
                    hasNextPage = false;
                }
            }
            while (hasNextPage);

            FeatureCollection responseCollection = new FeatureCollection(
                    "FeatureCollection",
                    features,
                    null
            );

            return new Dataset<>(new ByteArrayInputStream(mapper.writeValueAsBytes(responseCollection)));
        } catch (IOException | URISyntaxException | IllegalArgumentException ex) {
            LOG.debug("Failed retrieving OGC API source.", ex);
            throw new DataSourceRetrieverException("Failed retrieving OGC API source.", ex);
        }
    }

    private String required(DataSourceDefinitionType definition, String name) throws ImportParameterException {
        if (definition.getParameters() == null) {
            throw new ImportParameterException("Missing parameter: " + name);
        }
        return getParameterValue(name, definition.getParameters())
                .filter(value -> !value.isBlank())
                .orElseThrow(() -> new ImportParameterException("Missing parameter: " + name));
    }

    /** Validate syntax without DNS; HttpHelper retains source policy enforcement for every page. */
    private String collectionItemsUrl(String value) throws ImportParameterException {
        try {
            URI uri = new URI(value);
            String path = uri.getPath();
            if (!uri.isAbsolute()
                    || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null
                    || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null
                    || path == null
                    || path.isBlank()
                    || path.equals("/")) {
                throw new URISyntaxException("", "Collection URL required");
            }
            String collection = value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
            if (collection.endsWith("/collections")) {
                throw new URISyntaxException("", "Collection identifier required");
            }
            return collection.endsWith("/items") ? collection : collection + "/items";
        } catch (URISyntaxException invalid) {
            throw new ImportParameterException(
                    "Valid HTTP(S) collection URL without query, fragment or credentials required.", invalid);
        }
    }

    private void validateLiteralBbox(String value) throws ImportParameterException {
        try {
            String[] parts = value.split(",", -1);
            if (parts.length != 4) {
                throw new IllegalArgumentException();
            }
            double[] box = new double[4];
            for (int i = 0; i < 4; i++) {
                box[i] = Double.parseDouble(parts[i].trim());
                if (!Double.isFinite(box[i])) {
                    throw new IllegalArgumentException();
                }
            }
            if (box[0] < -180 || box[2] > 180 || box[1] < -90 || box[3] > 90 || box[0] >= box[2] || box[1] >= box[3]) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException invalid) {
            throw new ImportParameterException(
                    "bbox requires four finite, ordered CRS84 coordinates (west,south,east,north).", invalid);
        }
    }

    /**
     * Custom FeatureCollection with support for API defined metadata. Not-needed fields are omitted
     *
     * @param links links to further resources
     */
    private record FeatureCollection(
            String type,
            @JsonProperty List<Feature> features,
            @JsonProperty List<Link> links
    ) {

        record Feature(
                @JsonProperty String type,
                @JsonProperty String id,
                @JsonProperty Object geometry,
                @JsonProperty Object properties
        ) {
        }

        record Link(
                @JsonProperty String href,
                @JsonProperty String rel,
                @JsonProperty String type
        ) {
        }

        boolean hasNextLink() {
            return getNextLink() != null;
        }

        Link getNextLink() {
            if (links != null && !links.isEmpty()) {
                for (Link link : links) {
                    if (Objects.equals(link.rel, "next") && Objects.equals(link.type, "application/geo+json")) {
                        return link;
                    }
                }
            }
            return null;
        }
    }
}
