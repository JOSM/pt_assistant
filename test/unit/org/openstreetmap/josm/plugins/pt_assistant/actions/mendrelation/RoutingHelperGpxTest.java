// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;

/** The routing helper follows a GPX track over several ways in one go. */
class RoutingHelperGpxTest {
    private DataSet ds;
    private Node n1;
    private Node n2;
    private Node detour;
    private Way before;
    private Way next;
    private Way straightA;
    private Way straightB;
    private Way detourA;
    private Way detourB;
    private Relation route;

    @BeforeEach
    void build() throws Exception {
        RoutingHelperHarness.load(RoutingHelperHarness.MANAGUA_RUTA_6); // sets up preferences and projection
        ds = new DataSet();
        Node n0 = node(0, 0);
        n1 = node(0, 0.001);
        n2 = node(0, 0.002);
        Node n3 = node(0, 0.003);
        Node n4 = node(0, 0.004);
        detour = node(0.0015, 0.002);
        before = way(n0, n1);
        straightA = way(n1, n2);
        straightB = way(n2, n3);
        detourA = way(n1, detour);
        detourB = way(detour, n3);
        next = way(n3, n4);
        route = RoutingHelperHarness.busRoute(ds, before, next);
    }

    private Node node(double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(Node... nodes) {
        Way w = new Way();
        w.setNodes(List.of(nodes));
        w.put("highway", "tertiary");
        ds.addPrimitive(w);
        return w;
    }

    private static TrackEntry track(double... latLon) {
        List<LatLon> points = new ArrayList<>();
        for (int i = 0; i < latLon.length; i += 2) {
            points.add(new LatLon(latLon[i], latLon[i + 1]));
        }
        return new TrackEntry("gpx", points);
    }

    private RoutingHelperHarness helper(TrackEntry track) throws Exception {
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.useGpx(track);
        h.wayToReachAfterGap = next;
        return h;
    }

    private static List<List<Node>> nodesOf(List<Way> ways) {
        return ways.stream().map(Way::getNodes).toList();
    }

    @Test
    void followsTheTrackOverTheLongerRoadsInsteadOfTheShorterOnes() throws Exception {
        List<Way> path = helper(track(0, 0, 0, 0.001, 0.0015, 0.002, 0, 0.003, 0, 0.004)).findGpxPath(before, n1, next);

        assertEquals(List.of(detourA.getNodes(), detourB.getNodes()), nodesOf(path));
    }

    @Test
    void passesTheStopsListedBetweenTheTwoMembers() throws Exception {
        // the track runs straight, but the relation lists a stop on the detour between the two members
        Node stop = node(0.0015, 0.0021);
        route.setMembers(List.of(new org.openstreetmap.josm.data.osm.RelationMember("", before),
                new org.openstreetmap.josm.data.osm.RelationMember("platform", stop),
                new org.openstreetmap.josm.data.osm.RelationMember("", next)));
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        // a track that is within the corridor of both routes: it follows the detour's start and end
        h.useGpx(track(0, 0, 0, 0.001, 0.0007, 0.0015, 0.0015, 0.002, 0.0007, 0.0025, 0, 0.003, 0, 0.004));
        h.wayToReachAfterGap = next;

        assertEquals(List.of(detourA.getNodes(), detourB.getNodes()), nodesOf(h.findGpxPath(before, n1, next)));
    }

    @Test
    void followsTheStraightRoadsWhenTheTrackGoesStraight() throws Exception {
        List<Way> path = helper(track(0, 0, 0, 0.004)).findGpxPath(before, n1, next);

        assertEquals(List.of(straightA.getNodes(), straightB.getNodes()), nodesOf(path));
    }

    @Test
    void doesNotDriveAgainstTheDirectionOfTheTrack() throws Exception {
        List<Way> path = helper(track(0, 0.004, 0, 0)).findGpxPath(before, n1, next);

        assertTrue(path.isEmpty(), "the track runs the other way: " + path);
    }

    @Test
    void proposesNothingWhenNoRoadLeadsAlongTheTrack() throws Exception {
        List<Way> path = helper(track(0.01, 0, 0.01, 0.004)).findGpxPath(before, n1, next);

        assertTrue(path.isEmpty());
    }
}
