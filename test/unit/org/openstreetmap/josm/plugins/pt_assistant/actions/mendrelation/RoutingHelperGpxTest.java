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

    /**
     * A road to a station that is driven in and back out again, between two other roads. The nearest place on the
     * track is about as often one of the way in as one of the way out (recording of 2026-12-26, 10:24 and 29:20).
     */
    private List<Way> spoon(TrackEntry[] track) {
        Node[] main = {node(1, 0), node(1, 0.002), node(1, 0.004)};
        Way in = way(main[0], main[1]);
        Way out = way(main[1], main[2]);
        List<Node> handle = new ArrayList<>(List.of(main[1]));
        for (int i = 1; i <= 5; i++) {
            handle.add(node(1 + i * 0.001, 0.002));
        }
        List<Way> ways = new ArrayList<>(List.of(in));
        for (int i = 0; i < 5; i++) {
            ways.add(way(handle.get(i), handle.get(i + 1)));
        }
        for (int i = 5; i >= 1; i--) {
            ways.add(ways.get(i));
        }
        ways.add(out);
        // the bus drives back on the other side of the road
        track[0] = track(1, 0, 1, 0.002, 1.005, 0.002, 1.005, 0.00203, 1, 0.00203, 1, 0.004);
        return ways;
    }

    @Test
    void theWayBackOnARoadThatIsDrivenTwiceIsNotTurnedAround() throws Exception {
        TrackEntry[] track = new TrackEntry[1];
        List<Way> ways = spoon(track);
        route = RoutingHelperHarness.busRoute(ds, ways.toArray(Way[]::new));
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.useGpx(track[0]);

        h.alignMembersWithTrack();

        assertEquals(nodesOf(ways), nodesOf(StopLegConnector.routeWays(h.members)));
        assertEquals(0, h.journal().total(HelperJournal.Kind.REORDERED));
    }

    @Test
    void waysListedBackwardsAreTurnedAround() throws Exception {
        List<Way> ways = new ArrayList<>();
        Node last = node(2, 0);
        for (int i = 1; i <= 6; i++) {
            Node n = node(2, i * 0.001);
            ways.add(way(last, n));
            last = n;
        }
        List<Way> listed = List.of(ways.get(0), ways.get(4), ways.get(3), ways.get(2), ways.get(1), ways.get(5));
        route = RoutingHelperHarness.busRoute(ds, listed.toArray(Way[]::new));
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.useGpx(track(2, 0, 2, 0.006));

        h.alignMembersWithTrack();

        assertEquals(nodesOf(ways), nodesOf(StopLegConnector.routeWays(h.members)));
        assertEquals(4, h.journal().total(HelperJournal.Kind.REORDERED));
    }

    /** The track is driven round a block twice: that does not make the ways listed backwards right. */
    @Test
    void waysListedBackwardsOnALoopDrivenTwiceAreTurnedAround() throws Exception {
        Node[] c = {node(3, 0), node(3, 0.002), node(3, 0.004), node(3.003, 0.004), node(3.003, 0)};
        List<Way> ways = List.of(way(c[0], c[1]), way(c[1], c[2]), way(c[2], c[3]), way(c[3], c[4]));
        List<Way> listed = List.of(ways.get(3), ways.get(2), ways.get(1), ways.get(0));
        route = RoutingHelperHarness.busRoute(ds, listed.toArray(Way[]::new));
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.useGpx(track(3, 0, 3, 0.004, 3.003, 0.004, 3.003, 0, 3, 0, 3, 0.004, 3.003, 0.004, 3.003, 0));

        h.alignMembersWithTrack();

        assertEquals(nodesOf(ways), nodesOf(StopLegConnector.routeWays(h.members)));
    }

    /**
     * Another route takes the straight roads to the next way, but the track leaves by the detour, whose far end is not
     * connected here. The road on the track was only offered after "Shorter" (recording of 2026-12-26, 8:14).
     */
    @Test
    void theRoadAlongTheTrackIsOfferedNextToThePathOfAnotherRoute() throws Exception {
        detourB.setDeleted(true);
        RoutingHelperHarness.busRoute(ds, before, straightA, straightB, next).put("ref", "313");
        RoutingHelperHarness h = helper(track(0, 0, 0, 0.001, 0.0015, 0.002, 0.003, 0.003));
        h.currentNode = n1;

        h.findNextWayAfterDownload(before, n1, null);

        assertEquals(List.of(List.of(detourA), List.of(straightA, straightB)), h.multiWayProposals);
    }

    @Test
    void aRoadOnTheTrackThatThePathOfTheOtherRouteStartsWithIsNotOfferedAgain() throws Exception {
        RoutingHelperHarness.busRoute(ds, before, straightA, straightB, next).put("ref", "313");
        RoutingHelperHarness h = helper(track(0, 0, 0, 0.0016));
        h.currentNode = n1;

        h.findNextWayAfterDownload(before, n1, null);

        assertEquals(List.of(List.of(straightA, straightB)), h.multiWayProposals);
    }

    /**
     * The path that reaches the next way is within the corridor of the search, but most of it is too far from the track
     * to count as following it: the road that does follow it comes first (recording of 2026-12-26, 6:47).
     */
    @Test
    void aPathThatLeavesTheTrackComesAfterTheRoadThatFollowsIt() throws Exception {
        // the straight roads lie some 45 m beside the track, and only the first road of the detour is on it
        detourB.setDeleted(true);
        Node aside = node(0.0004, 0.0029);
        Way along = way(n1, node(0.0004, 0.0012), aside);
        RoutingHelperHarness h = helper(track(0, 0, 0, 0.001, 0.0004, 0.0012, 0.0004, 0.0029, 0, 0.003, 0, 0.004));
        h.currentNode = n1;
        List<Way> path = h.findGpxPath(before, n1, next);
        assertEquals(nodesOf(List.of(straightA, straightB)), nodesOf(path));

        h.findNextWayAfterDownload(before, n1, null);

        assertEquals(List.of(nodesOf(List.of(along)), nodesOf(path)),
            h.multiWayProposals.subList(0, 2).stream().map(RoutingHelperGpxTest::nodesOf).toList());
    }

    /** The helper asks about ways that go on beyond the last stop, where the track ends. */
    @Test
    void theWaysBeyondTheLastStopAreOfferedForRemoval() throws Exception {
        List<org.openstreetmap.josm.data.osm.RelationMember> list = new ArrayList<>();
        for (double lon : new double[] {0.0005, 0.0015}) {
            Node stop = node(-0.00005, lon);
            stop.put("highway", "bus_stop");
            stop.put("public_transport", "platform");
            list.add(new org.openstreetmap.josm.data.osm.RelationMember("platform", stop));
        }
        for (Way way : List.of(before, straightA, straightB, next)) {
            list.add(new org.openstreetmap.josm.data.osm.RelationMember("", way));
        }
        route.setMembers(list);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.useGpx(track(0, 0, 0, 0.0015));

        h.proposeLegs(() -> { });

        assertEquals(List.of(straightB, next), h.offeredWays());
    }
}
