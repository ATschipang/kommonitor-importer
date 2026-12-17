package org.n52.kommonitor.importer.analysis;

import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Target;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.n52.kommonitor.datamanagement.api.ApiClient;
import org.n52.kommonitor.datamanagement.api.client.GeoresourcesApi;
import org.n52.kommonitor.datamanagement.api.client.IndicatorsApi;
import org.n52.kommonitor.datamanagement.api.client.SpatialUnitsApi;
import org.n52.kommonitor.models.CommonMetadataType;
import org.n52.kommonitor.models.IndicatorOverviewType;
import org.n52.kommonitor.models.IndicatorSpatialUnitJoinItem;
import org.n52.kommonitor.models.PermissionLevelType;
import org.n52.kommonitor.models.SpatialUnitHierarchyMembershipType;
import org.n52.kommonitor.models.SpatialUnitOverviewType;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.HttpClientErrorException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

public class AnalysisTargetAccessTest {

    IndicatorsApi indicators = mock(IndicatorsApi.class);
    SpatialUnitsApi spatial = mock(SpatialUnitsApi.class);
    GeoresourcesApi geo = mock(GeoresourcesApi.class);
    ObjectMapper mapper = new ObjectMapper();
    AnalysisTargetAccess access = new AnalysisTargetAccess(indicators, spatial, geo, mapper);

    @Test
    @DisplayName("Test missing target and viewer are rejected but editor and creator use effective rights")
    void testMissingTargetAndViewerAreRejectedButEditorAndCreatorUseEffectiveRights() {
        Assertions.assertEquals(
                400,
                Assertions.assertThrows(AnalysisRejectedException.class, () -> access.requireWrite(null))
                        .getStatus());
        Target target = new Target("INDICATOR", "i", "s");
        for (PermissionLevelType permission : PermissionLevelType.values()) {
            when(indicators.getIndicatorById("i"))
                    .thenReturn(new IndicatorOverviewType().userPermissions(List.of(permission)));
            if (permission == PermissionLevelType.VIEWER) {
                Assertions.assertEquals(
                        403,
                        Assertions.assertThrows(AnalysisRejectedException.class, () -> access.requireWrite(target))
                                .getStatus());
            } else {
                Assertions.assertDoesNotThrow(() -> access.requireWrite(target));
            }
        }
        verifyNoInteractions(geo, spatial);
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    private void authenticate(Map<String, Object> claims) {
        Jwt jwt = Jwt.withTokenValue("test-token")
                .header("alg", "RS256")
                .subject("alice")
                .claims(c -> c.putAll(claims))
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, List.of()));
    }

    @Test
    @DisplayName("Test new resources use only realm roles for the existing group based creation decision")
    void testNewResourcesUseOnlyRealmRolesForTheExistingGroupBasedCreationDecision() {
        for (String type : List.of("INDICATOR", "SPATIAL_UNIT", "GEORESOURCE")) {
            Target target = new Target(type, null, type.equals("INDICATOR") ? "s" : null);
            for (String role : List.of(
                    "kommonitor-creator", "kommune.unit-resources-creator", "kommune.client-resources-creator")) {
                authenticate(Map.of("realm_access", Map.of("roles", List.of(role))));
                Assertions.assertDoesNotThrow(() -> access.requireWrite(target), type + " " + role);
            }
            for (String role : List.of(
                    "kommune-viewer",
                    "kommune-editor",
                    "kommune-creator",
                    "kommune.unit-resources-editor",
                    "kommune.client-users-creator",
                    "unit-resources-creator",
                    "kommune.unit-resources-creator-extra")) {
                authenticate(Map.of("realm_access", Map.of("roles", List.of(role))));
                Assertions.assertEquals(
                        403,
                        Assertions.assertThrows(
                                        AnalysisRejectedException.class, () -> access.requireWrite(target), role)
                                .getStatus());
            }
            authenticate(Map.of(
                    "resource_access",
                    Map.of(
                            "importer",
                            Map.of("roles", List.of("kommonitor-creator", "kommune.unit-resources-creator"))),
                    "groups",
                    List.of("/kommune")));
            Assertions.assertEquals(
                    403,
                    Assertions.assertThrows(AnalysisRejectedException.class, () -> access.requireWrite(target))
                            .getStatus());
        }
        verifyNoInteractions(indicators, spatial, geo);
    }

    @Test
    @DisplayName("Test new resource without verified token is unauthorized")
    void testNewResourceWithoutVerifiedTokenIsUnauthorized() {
        Target target = new Target("SPATIAL_UNIT", null, null);
        Assertions.assertEquals(
                401,
                Assertions.assertThrows(AnalysisRejectedException.class, () -> access.requireWrite(target))
                        .getStatus());
        authenticate(Map.of("realm_access", Map.of("roles", List.of("kommonitor-creator"))));
        SecurityContextHolder.getContext().getAuthentication().setAuthenticated(false);
        Assertions.assertEquals(
                401,
                Assertions.assertThrows(AnalysisRejectedException.class, () -> access.requireWrite(target))
                        .getStatus());
        verifyNoInteractions(indicators, spatial, geo);
    }

    @Test
    @DisplayName("Test role based provider never grants the two argument resource creation check")
    void testRoleBasedProviderNeverGrantsTheTwoArgumentResourceCreationCheck() {
        ReflectionTestUtils.setField(access, "accessControlProfile", "role-based");
        authenticate(Map.of(
                "realm_access", Map.of("roles", List.of("kommonitor-creator", "kommune.unit-resources-creator"))));
        Assertions.assertEquals(
                403,
                Assertions.assertThrows(
                                AnalysisRejectedException.class,
                                () -> access.requireWrite(new Target("GEORESOURCE", null, null)))
                        .getStatus());
        verifyNoInteractions(indicators, spatial, geo);
    }

    @Test
    @DisplayName("Test reads exact feature IDs and all historical string values without generated model loss")
    void testReadsExactFeatureIdsAndAllHistoricalStringValuesWithoutGeneratedModelLoss() throws Exception {
        when(indicators.getIndicatorById("i"))
                .thenReturn(new IndicatorOverviewType()
                        .applicableSpatialUnits(List.of(new IndicatorSpatialUnitJoinItem().spatialUnitId("s"))));
        when(spatial.getAllSpatialUnitFeaturesById("s", null))
                .thenReturn(
                        "{\"type\":\"FeatureCollection\",\"features\":[{\"id\":\"technical-id\",\"properties\":{\"ID\":\"001\"}}]}"
                                .getBytes(StandardCharsets.UTF_8));
        ApiClient client = new ApiClient();
        when(indicators.getApiClient()).thenReturn(client);
        JsonNode history = mapper.readTree(
                "[{\"ID\":\"001\",\"DATE_2023-01-01\":\"-2.5\",\"DATE_2025-01-01\":\"19\",\"DATE_2024-01-01\":null}]");
        when(indicators.invokeAPI(eq("/indicators/i/s/without-geometry"), eq(HttpMethod.GET), isNull(), any()))
                .thenReturn((ResponseEntity) ResponseEntity.ok(history));
        AnalysisModels.Reference reference = access.reference(new Target("INDICATOR", "i", "s"));
        Assertions.assertEquals(Set.of("001"), reference.keys);
        Assertions.assertEquals(-2.5, reference.minimum);
        Assertions.assertEquals(19, reference.maximum);
        Assertions.assertEquals(3, reference.dates.get("001").size());
        verifyNoInteractions(geo);
    }

    @Test
    @DisplayName("Test missing target relation keeps spatial keys without requesting unavailable series")
    void testMissingTargetRelationKeepsSpatialKeysWithoutRequestingUnavailableSeries() throws Exception {
        when(spatial.getAllSpatialUnitFeaturesById("s", null))
                .thenReturn("{\"type\":\"FeatureCollection\",\"features\":[{\"properties\":{\"ID\":\"001\"}}]}"
                        .getBytes(StandardCharsets.UTF_8));
        when(indicators.getApiClient()).thenReturn(new ApiClient());
        when(indicators.invokeAPI(anyString(), eq(HttpMethod.GET), isNull(), any()))
                .thenThrow(HttpClientErrorException.create(
                        HttpStatus.FORBIDDEN, "missing relation", HttpHeaders.EMPTY, new byte[0], null));
        for (List<IndicatorSpatialUnitJoinItem> relations : List.of(
                List.<IndicatorSpatialUnitJoinItem>of(),
                List.of(new IndicatorSpatialUnitJoinItem().spatialUnitId("other")))) {
            when(indicators.getIndicatorById("i"))
                    .thenReturn(new IndicatorOverviewType()
                            .userPermissions(List.of(PermissionLevelType.EDITOR))
                            .applicableSpatialUnits(relations));
            Target target = new Target("INDICATOR", "i", "s");
            access.requireWrite(target);
            AnalysisModels.Reference reference = access.reference(target);
            Assertions.assertEquals(Set.of("001"), reference.keys);
            Assertions.assertTrue(reference.dates.isEmpty());
            Assertions.assertNull(reference.minimum);
            Assertions.assertNull(reference.maximum);
        }
        verify(indicators, never()).invokeAPI(anyString(), any(), any(), any());
    }

    @Test
    @DisplayName("Test reads only geometry name and CRS from the authorized target response")
    void testReadsOnlyGeometryNameAndCrsFromTheAuthorizedTargetResponse() throws Exception {
        when(spatial.getAllSpatialUnitFeaturesById("s", null))
                .thenReturn(
                        """
                {"type":"FeatureCollection","features":[
                  {"id":"technical","properties":{"ID":"001","internal":"hidden"},"geometry":{"type":"Point","coordinates":[7,51]}},
                  {"properties":{"ID":"001","NAME":"  Nord  "},"geometry":{"type":"Point","coordinates":[7,51]}},
                  {"properties":{"ID":"001","NAME":"Other name"},"geometry":{"type":"Point","coordinates":[7,51]}},
                  {"properties":{"ID":"001","NAME":"Alt-Nord"},"geometry":{"type":"Point","coordinates":[8,51]}},
                  {"id":"002","properties":{"NAME":23},"geometry":{"type":"Point","coordinates":[9,51]}},
                  {"id":"003","geometry":null}
                ]}
                """
                                .getBytes(StandardCharsets.UTF_8));
        when(spatial.getSpatialUnitsById("s"))
                .thenReturn(new SpatialUnitOverviewType()
                        .metadata(new CommonMetadataType().sridEPSG(BigDecimal.valueOf(4326))));

        AnalysisModels.Reference reference = access.referenceWithGeometry(new Target("INDICATOR", null, "s"));
        Assertions.assertEquals(Set.of("001", "002", "003"), reference.keys);
        Assertions.assertEquals(Set.of("001", "002"), reference.geometriesByKey.keySet());
        Assertions.assertEquals(2, reference.geometriesByKey.get("001").size());
        for (JsonNode geometry : reference.geometriesByKey.get("001").keySet()) {
            Assertions.assertFalse(geometry.has("internal"));
            Assertions.assertEquals("Point", geometry.path("type").asText());
        }
        Assertions.assertEquals(
                List.of("Nord", "Alt-Nord"),
                new ArrayList<>(reference.geometriesByKey.get("001").values()));
        Assertions.assertEquals(
                List.of(""),
                new ArrayList<>(reference.geometriesByKey.get("002").values()));
        Assertions.assertEquals(4326, reference.geometrySrid);
        verify(spatial).getAllSpatialUnitFeaturesById("s", null);
        verify(spatial).getSpatialUnitsById("s");
        verifyNoMoreInteractions(spatial);
        verifyNoInteractions(indicators, geo);
    }

    @Test
    @DisplayName("Test unavailable map metadata leaves the authorized key check intact")
    void testUnavailableMapMetadataLeavesTheAuthorizedKeyCheckIntact() throws Exception {
        when(spatial.getAllSpatialUnitFeaturesById("s", null))
                .thenReturn(
                        """
                {"type":"FeatureCollection","features":[
                  {"id":"001","geometry":{"type":"Point","coordinates":[7,51]}}
                ]}
                """
                                .getBytes(StandardCharsets.UTF_8));
        when(spatial.getSpatialUnitsById("s"))
                .thenThrow(HttpClientErrorException.create(
                        HttpStatus.FORBIDDEN, "denied", HttpHeaders.EMPTY, new byte[0], null));

        AnalysisModels.Reference reference = access.referenceWithGeometry(new Target("INDICATOR", null, "s"));
        Assertions.assertEquals(Set.of("001"), reference.keys);
        Assertions.assertNull(reference.geometrySrid);
    }

    @Test
    @DisplayName("Test reference for aggregate checks keeps keys without collecting map geometry")
    void testReferenceForAggregateChecksKeepsKeysWithoutCollectingMapGeometry() throws Exception {
        when(spatial.getAllSpatialUnitFeaturesById("s", null))
                .thenReturn(
                        """
                {"type":"FeatureCollection","features":[
                  {"id":"001","geometry":{"type":"Point","coordinates":[7,51]}}
                ]}
                """
                                .getBytes(StandardCharsets.UTF_8));

        AnalysisModels.Reference reference = access.reference(new Target("INDICATOR", null, "s"));
        Assertions.assertEquals(Set.of("001"), reference.keys);
        Assertions.assertTrue(reference.geometriesByKey.isEmpty());
        Assertions.assertNull(reference.geometrySrid);
        verify(spatial, never()).getSpatialUnitsById(anyString());
    }

    @Test
    @DisplayName("Test denied geometry read never falls back to another source")
    void testDeniedGeometryReadNeverFallsBackToAnotherSource() {
        when(spatial.getAllSpatialUnitFeaturesById("s", null))
                .thenThrow(HttpClientErrorException.create(
                        HttpStatus.FORBIDDEN, "denied", HttpHeaders.EMPTY, new byte[0], null));

        Assertions.assertThrows(
                HttpClientErrorException.Forbidden.class,
                () -> access.reference(new Target("INDICATOR", null, "s")));
        verify(spatial).getAllSpatialUnitFeaturesById("s", null);
        verifyNoMoreInteractions(spatial);
        verifyNoInteractions(indicators, geo);
    }

    @Test
    @DisplayName("Test existing target relation does not hide series authorization failure")
    void testExistingTargetRelationDoesNotHideSeriesAuthorizationFailure() {
        when(spatial.getAllSpatialUnitFeaturesById("s", null))
                .thenReturn("{\"type\":\"FeatureCollection\",\"features\":[]}".getBytes(StandardCharsets.UTF_8));
        when(indicators.getIndicatorById("i"))
                .thenReturn(new IndicatorOverviewType()
                        .applicableSpatialUnits(List.of(new IndicatorSpatialUnitJoinItem().spatialUnitId("s"))));
        when(indicators.getApiClient()).thenReturn(new ApiClient());
        when(indicators.invokeAPI(anyString(), eq(HttpMethod.GET), isNull(), any()))
                .thenThrow(HttpClientErrorException.create(
                        HttpStatus.FORBIDDEN, "denied", HttpHeaders.EMPTY, new byte[0], null));
        Assertions.assertThrows(
                HttpClientErrorException.Forbidden.class,
                () -> access.reference(new Target("INDICATOR", "i", "s")));
        verify(indicators).invokeAPI(eq("/indicators/i/s/without-geometry"), eq(HttpMethod.GET), isNull(), any());
    }

    @Test
    @DisplayName("Test unknown spatial unit is an explicit existing rejection")
    void testUnknownSpatialUnitIsAnExplicitExistingRejection() {
        when(spatial.getAllSpatialUnitFeaturesById("missing", null))
                .thenThrow(HttpClientErrorException.create(
                        HttpStatus.NOT_FOUND, "missing", HttpHeaders.EMPTY, new byte[0], null));
        AnalysisRejectedException failure = Assertions.assertThrows(
                AnalysisRejectedException.class, () -> access.reference(new Target("INDICATOR", null, "missing")));
        Assertions.assertEquals("UNKNOWN_SPATIAL_UNIT", failure.getCode());
        Assertions.assertEquals(422, failure.getStatus());
    }

    @Test
    @DisplayName("Test CRS extent uses indicator or existing spatial target and readable top level for other targets")
    void testCrsExtentUsesIndicatorOrExistingSpatialTargetAndReadableTopLevelForOtherTargets() throws Exception {
        byte[] features =
                "{\"type\":\"FeatureCollection\",\"features\":[{\"geometry\":{\"type\":\"Point\",\"coordinates\":[7,51]}},{\"geometry\":{\"type\":\"Point\",\"coordinates\":[8,52]}}]}"
                        .getBytes(StandardCharsets.UTF_8);
        when(spatial.getAllSpatialUnitFeaturesById(anyString(), isNull())).thenReturn(features);
        when(spatial.getSpatialUnits())
                .thenReturn(List.of(
                        new SpatialUnitOverviewType()
                                .spatialUnitId("child")
                                .hierarchies(List.of(new SpatialUnitHierarchyMembershipType()
                                        .hierarchyId("hierarchy")
                                        .hierarchyLevel(1)
                                        .nextUpperSpatialUnitId("root"))),
                        new SpatialUnitOverviewType().spatialUnitId("root").spatialUnitLevel("Region")));
        for (Target target : List.of(
                new Target("INDICATOR", "i", "s"),
                new Target("SPATIAL_UNIT", "existing", null),
                new Target("GEORESOURCE", "g", null),
                new Target("SPATIAL_UNIT", null, null))) {
            Assertions.assertArrayEquals(new double[] {7, 51, 8, 52}, access.crsExtent(target));
        }
        verify(spatial).getAllSpatialUnitFeaturesById("s", null);
        verify(spatial).getAllSpatialUnitFeaturesById("existing", null);
        verify(spatial, times(2)).getAllSpatialUnitFeaturesById("root", null);
        verify(spatial, times(2)).getSpatialUnits();
        verifyNoInteractions(indicators, geo);
    }

    @Test
    @DisplayName("Test no readable CRS reference does not invent extent or perform writes")
    void testNoReadableCrsReferenceDoesNotInventExtentOrPerformWrites() throws Exception {
        Target target = new Target("GEORESOURCE", null, null);
        when(spatial.getSpatialUnits()).thenReturn(List.of());
        Assertions.assertNull(access.crsExtent(target));
        when(spatial.getSpatialUnits())
                .thenThrow(HttpClientErrorException.create(
                        HttpStatus.FORBIDDEN, "forbidden", HttpHeaders.EMPTY, new byte[0], null));
        Assertions.assertNull(access.crsExtent(target));
        when(spatial.getAllSpatialUnitFeaturesById("s", null))
                .thenReturn("{\"type\":\"FeatureCollection\",\"features\":[]}".getBytes());
        Assertions.assertNull(access.crsExtent(new Target("INDICATOR", null, "s")));
        verifyNoInteractions(indicators, geo);
        verify(spatial, times(2)).getSpatialUnits();
        verify(spatial).getAllSpatialUnitFeaturesById("s", null);
        verifyNoMoreInteractions(spatial);
    }

    @Test
    @DisplayName("Test unknown CRS target and invalid management data remain explicit failures")
    void testUnknownCrsTargetAndInvalidManagementDataRemainExplicitFailures() throws Exception {
        when(spatial.getAllSpatialUnitFeaturesById("s", null))
                .thenThrow(HttpClientErrorException.create(
                        HttpStatus.NOT_FOUND, "missing", HttpHeaders.EMPTY, new byte[0], null));
        Assertions.assertEquals(
                "UNKNOWN_SPATIAL_UNIT",
                Assertions.assertThrows(
                                AnalysisRejectedException.class,
                                () -> access.crsExtent(new Target("SPATIAL_UNIT", "s", null)))
                        .getCode());
        doReturn("{}".getBytes(StandardCharsets.UTF_8)).when(spatial).getAllSpatialUnitFeaturesById("s", null);
        Assertions.assertThrows(
                AnalysisRejectedException.class, () -> access.crsExtent(new Target("INDICATOR", "i", "s")));
        when(spatial.getAllSpatialUnitFeaturesById("s", null))
                .thenReturn(
                        "{\"type\":\"FeatureCollection\",\"features\":[{\"geometry\":{\"type\":\"Point\",\"coordinates\":[500000,5700000]}}]}"
                                .getBytes(StandardCharsets.UTF_8));
        Assertions.assertThrows(
                AnalysisRejectedException.class, () -> access.crsExtent(new Target("INDICATOR", "i", "s")));
    }
}
