// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.preferences.JosmUrls;
import org.openstreetmap.josm.io.GpxReader;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.ComparisonResult;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.spi.preferences.Config;

class GpxRouteComparisonTest {
    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
        Config.setUrlsProvider(JosmUrls.getInstance());
    }

    @Test
    void missingFalsePositivePreferenceDoesNotCrashValidation() {
        Config.setPreferencesInstance(new Preferences());
        DataSet data = new DataSet();
        Node a = node(data, 50.85, 4.35);
        Node b = node(data, 50.85, 4.36);
        Way way = way(data, a, b);

        assertFalse(org.openstreetmap.josm.plugins.pt_assistant.validation.GpxItineraryChecker
                .isFalsePositive("Bus 3", way));
    }
    @Test
    void detectsDivergingWayAndUncoveredGpxSegment() {
        DataSet data = new DataSet();
        Node a = node(data, 50.8500, 4.3500);
        Node b = node(data, 50.8500, 4.3520);
        Node detour = node(data, 50.8510, 4.3530);
        Node c = node(data, 50.8500, 4.3540);
        Way w1 = way(data, a, b);
        Way w2 = way(data, b, detour);
        Way w3 = way(data, detour, c);

        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("ref", "3");
        route.addMember(new RelationMember("stop", a));
        route.addMember(new RelationMember("stop", c));
        route.addMember(new RelationMember("", w1));
        route.addMember(new RelationMember("", w2));
        route.addMember(new RelationMember("", w3));
        data.addPrimitive(route);

        TrackEntry straightTrack = new TrackEntry("Bus 3", List.of(
                new LatLon(50.8500, 4.3500),
                new LatLon(50.8500, 4.3520),
                new LatLon(50.8500, 4.3530),
                new LatLon(50.8500, 4.3540)));

        List<ComparisonResult> results = GpxRouteComparison.compare(
                ComposedBusRoutes.build(List.of(route)),
                List.of(straightTrack),
                25.0,
                50.0);

        assertEquals(1, results.size());
        ComparisonResult res = results.get(0);
        assertFalse(res.reversed());
        assertFalse(res.hasGaps());
        assertEquals(List.of(w2, w3), res.divergingWays());
        // the detour runs up to 110 m from the track: most of it is off the track
        assertEquals(List.of(w2, w3), res.offTrackWays());
        assertFalse(res.uncoveredGpxSegments().isEmpty());
        assertTrue(res.maxDeviationMetres() > 90.0);
        assertTrue(res.stopIssues().isEmpty());
    }

    @Test
    void flagsReversedRouteAndExtractsGpxReaderTracks() throws Exception {
        String gpxXml = "<?xml version='1.0' encoding='utf-8'?>"
                + "<gpx version='1.1' xmlns='http://www.topografix.com/GPX/1/1'>"
                + "  <trk><name>Bus 3 - Dir 0</name><trkseg>"
                + "    <trkpt lat='50.8500' lon='4.3500'/>"
                + "    <trkpt lat='50.8500' lon='4.3540'/>"
                + "  </trkseg></trk>"
                + "</gpx>";
        GpxReader reader = new GpxReader(new ByteArrayInputStream(gpxXml.getBytes(StandardCharsets.UTF_8)));
        reader.parse(false);
        List<TrackEntry> tracks = GpxRouteComparison.extractTracks(reader.getGpxData(), "fallback");
        assertEquals(1, tracks.size());
        assertEquals("Bus 3 - Dir 0", tracks.get(0).name());

        DataSet data = new DataSet();
        Node a = node(data, 50.8500, 4.3540);
        Node b = node(data, 50.8500, 4.3500);
        Way ab = way(data, a, b);
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.addMember(new RelationMember("", ab));
        data.addPrimitive(route);

        List<ComparisonResult> results = GpxRouteComparison.compare(
                ComposedBusRoutes.build(List.of(route)), tracks, 25.0, 50.0);
        assertEquals(1, results.size());
        assertTrue(results.get(0).reversed());
        assertTrue(results.get(0).divergingWays().isEmpty());
    }

    @Test
    void prioritizesTagMatchedRoutesAndSkipsRoutesOutsideGpxBBox() {
        DataSet data = new DataSet();

        // Route 1: explicitly tagged with gtfs:shape_id pointing to track B.
        Node a1 = node(data, 51.2100, 4.4000);
        Node b1 = node(data, 51.2100, 4.4100);
        Way w1 = way(data, a1, b1);
        Relation taggedRoute = new Relation();
        taggedRoute.put("type", "route");
        taggedRoute.put("route", "bus");
        taggedRoute.put("gtfs:shape_id", "gw:delijn:1001177");
        taggedRoute.addMember(new RelationMember("", w1));
        data.addPrimitive(taggedRoute);

        // Route 2: ~50 km away (Brussels), outside the Antwerp GPX BBOX.
        Node a2 = node(data, 50.8500, 4.3500);
        Node b2 = node(data, 50.8500, 4.3600);
        Way w2 = way(data, a2, b2);
        Relation farRoute = new Relation();
        farRoute.put("type", "route");
        farRoute.put("route", "bus");
        farRoute.addMember(new RelationMember("", w2));
        data.addPrimitive(farRoute);

        TrackEntry trackA = new TrackEntry("GTFS Bus 1 (gw:delijn:9999999)", List.of(
                new LatLon(51.2100, 4.4000),
                new LatLon(51.2100, 4.4100)));
        TrackEntry trackB = new TrackEntry("GTFS Bus 1 (gw:delijn:1001177)", List.of(
                new LatLon(51.2105, 4.4000),
                new LatLon(51.2105, 4.4100)));

        List<Relation> candidates = GpxRouteComparison.filterCandidateRelations(
                data, List.of(trackA, trackB), GpxRouteComparison.DEFAULT_BBOX_BUFFER_METRES);
        assertEquals(List.of(taggedRoute), candidates);

        List<ComparisonResult> results = GpxRouteComparison.compare(
                ComposedBusRoutes.build(List.of(taggedRoute, farRoute)),
                List.of(trackA, trackB),
                25.0,
                50.0);
        assertEquals(1, results.size());
        assertEquals(taggedRoute, results.get(0).relation());
        assertEquals(trackB, results.get(0).track());

        // Validator check flags divergence on tagged route and ignores untagged route.
        org.openstreetmap.josm.plugins.pt_assistant.validation.PTAssistantValidatorTest validator =
                new org.openstreetmap.josm.plugins.pt_assistant.validation.PTAssistantValidatorTest();
        List<org.openstreetmap.josm.data.validation.TestError> taggedErrors =
                org.openstreetmap.josm.plugins.pt_assistant.validation.GpxItineraryChecker.checkRelation(
                        validator, taggedRoute, List.of(trackA, trackB));
        assertFalse(taggedErrors.isEmpty());
        assertEquals(
                org.openstreetmap.josm.plugins.pt_assistant.validation.PTAssistantValidatorTest.ERROR_CODE_GPX_ITINERARY_DIVERGENCE,
                taggedErrors.get(0).getCode());

        List<org.openstreetmap.josm.data.validation.TestError> untaggedErrors =
                org.openstreetmap.josm.plugins.pt_assistant.validation.GpxItineraryChecker.checkRelation(
                        validator, farRoute, List.of(trackA, trackB));
        assertTrue(untaggedErrors.isEmpty());
    }

    /** A way that bulges 30 m from a straight track for a short stretch diverges, but mostly follows the track. */
    @Test
    void wayCuttingACornerIsNotOffTheTrack() {
        DataSet data = new DataSet();
        Node a = node(data, 50.8500, 4.3500);
        Node bulge = node(data, 50.85027, 4.3510); // ~30 m north, in the middle
        Node b = node(data, 50.8500, 4.3520);
        Node c = node(data, 50.8500, 4.3560);
        Way curved = way(data, a, bulge);
        curved.addNode(b);
        Way straight = way(data, b, c);
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.addMember(new RelationMember("", curved));
        route.addMember(new RelationMember("", straight));
        data.addPrimitive(route);
        TrackEntry track = new TrackEntry("Bus 4", List.of(new LatLon(50.8500, 4.3500), new LatLon(50.8500, 4.3560)));

        ComparisonResult res = GpxRouteComparison.compareToTrack(ComposedBusRoutes.build(List.of(route)), track,
                25.0, 50.0);
        assertEquals(List.of(curved), res.divergingWays());
        assertTrue(res.offTrackWays().isEmpty());
    }

    @Test
    void removingWaysKeepsStopsAndPlatforms() {
        DataSet data = new DataSet();
        Node a = node(data, 50.85, 4.35);
        Node b = node(data, 50.85, 4.36);
        Way road = way(data, a, b);
        Way platformArea = way(data, node(data, 50.8501, 4.35), node(data, 50.8501, 4.351));
        Way other = way(data, b, node(data, 50.85, 4.37));
        Relation route = new Relation();
        route.addMember(new RelationMember("stop", a));
        route.addMember(new RelationMember("platform", platformArea));
        route.addMember(new RelationMember("", road));
        route.addMember(new RelationMember("", other));
        route.addMember(new RelationMember("", road));
        data.addPrimitive(route);

        List<RelationMember> kept = GpxRouteComparison.membersWithout(route, List.of(road, platformArea));
        assertEquals(List.of(a, platformArea, other), kept.stream().map(RelationMember::getMember).toList());
    }

    private static Node node(DataSet data, double lat, double lon) {
        Node node = new Node(new LatLon(lat, lon));
        node.put("public_transport", "stop_position");
        data.addPrimitive(node);
        return node;
    }

    private static Way way(DataSet data, Node a, Node b) {
        Way way = new Way();
        way.setNodes(List.of(a, b));
        data.addPrimitive(way);
        return way;
    }
}
