// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.plugins.pt_assistant.network.StopVisit;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.spi.preferences.Config;

class UnplacedStopWaysTest {

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    private final DataSet ds = new DataSet();
    private long nextId = 1;

    private Node node(double lon, double lat) {
        Node n = new Node(nextId++, 1);
        n.setCoor(new LatLon(51.0 + lat, 4.0 + lon));
        ds.addPrimitive(n);
        return n;
    }

    private Node stopPosition(double lon, String name) {
        Node n = node(lon, 0);
        n.put("public_transport", "stop_position");
        n.put("bus", "yes");
        n.put("name", name);
        return n;
    }

    private Node platform(double lon, double lat, String name) {
        Node n = node(lon, lat);
        n.put("highway", "bus_stop");
        n.put("public_transport", "platform");
        n.put("name", name);
        return n;
    }

    private Way way(Node... nodes) {
        Way w = new Way(nextId++, 1);
        w.setNodes(List.of(nodes));
        w.put("highway", "residential");
        ds.addPrimitive(w);
        return w;
    }

    private Relation route(List<OsmPrimitive> stops, Way... ways) {
        Relation r = new Relation(nextId++, 1);
        r.put("type", "route");
        r.put("route", "bus");
        List<RelationMember> members = new ArrayList<>();
        for (OsmPrimitive s : stops) {
            members.add(new RelationMember("stop_position".equals(s.get("public_transport")) ? "stop" : "platform", s));
        }
        for (Way w : ways) {
            members.add(new RelationMember("", w));
        }
        r.setMembers(members);
        ds.addPrimitive(r);
        return r;
    }

    /** Finds a way for each unplaced visit the way the button does, and plans the insertion. */
    private UnplacedStopWays.Result run(Relation r) {
        Trip trip = PtNetwork.build(List.of(r)).trip(r);
        Map<StopVisit, Way> found = new HashMap<>();
        for (StopVisit v : trip.visits()) {
            if (!v.placed()) {
                Way w = StopWayFinder.find(r, r.getMember(v.memberIndex()));
                if (w != null) {
                    found.put(v, w);
                }
            }
        }
        return UnplacedStopWays.plan(r, trip, found);
    }

    private static List<Way> ways(List<RelationMember> members) {
        return members.stream().filter(RelationMember::isWay).map(RelationMember::getWay).toList();
    }

    /** a - b - c - d: the route has ab and cd (a gap); the stop between lies near bc, which joins ab at b. */
    @Test
    void wayGoesBetweenTheWaysOfTheNeighbouringStops() {
        Node a = stopPosition(0, "A");
        Node b = node(0.001, 0);
        Node c = node(0.002, 0);
        Node d = stopPosition(0.003, "D");
        Way ab = way(a, b);
        Way bc = way(b, c);
        Way cd = way(c, d);
        Node p = platform(0.0015, 0.00005, "Between"); // ~6 m north of bc
        Relation r = route(List.of(a, p, d), ab, cd);

        UnplacedStopWays.Result result = run(r);
        assertEquals(List.of(ab, bc, cd), ways(result.members()));
        assertEquals(List.of(bc), result.inPlace());
        assertTrue(result.atEnd().isEmpty());
        // stops stay first, in their order
        assertSame(a, result.members().get(0).getMember());
        assertSame(p, result.members().get(1).getMember());
    }

    @Test
    void wayJoiningWhereTheRouteEntersGoesBefore() {
        Node x = node(-0.001, 0);
        Node a = node(0, 0);
        Node b = stopPosition(0.001, "B");
        Way xa = way(x, a);
        Way ab = way(a, b);
        Node p = platform(-0.0005, 0.00005, "Before");
        Relation r = route(List.of(p, b), ab);

        assertEquals(List.of(xa, ab), ways(run(r).members()));
    }

    @Test
    void unconnectedWayGoesAtTheEndAndWaysAlreadyInTheRouteAreReported() {
        Node a = stopPosition(0, "A");
        Node b = node(0.001, 0);
        Way ab = way(a, b);
        Node far1 = node(0.01, 0.01);
        Node far2 = node(0.011, 0.01);
        Way elsewhere = way(far1, far2);
        Node p = platform(0.0105, 0.01005, "Elsewhere");
        Relation r = route(List.of(a, p), ab);

        UnplacedStopWays.Result result = run(r);
        assertEquals(List.of(ab, elsewhere), ways(result.members()));
        assertEquals(List.of(elsewhere), result.atEnd());
        assertFalse(result.members().isEmpty());
    }

    /** Ten ways in a row along one street, w0 .. w9, and a platform ~6 m from the middle of way {@code i}. */
    private Way[] street() {
        Way[] w = new Way[10];
        Node previous = node(0, 0);
        for (int i = 0; i < w.length; i++) {
            Node next = node(0.001 * (i + 1), 0);
            w[i] = way(previous, next);
            previous = next;
        }
        return w;
    }

    private Node platformAt(int i, String name) {
        return platform(0.001 * i + 0.0005, 0.00005, name);
    }

    /**
     * After most of a route's ways were removed, only w4 and w5 are left, with the stops C and D next to them. The
     * ways found for A and B, whose stops come first, go before w4, and those for E and F after w5, each in the order
     * of the stops; none of them joins w4 or w5. They used to all go at the end.
     */
    @Test
    void waysThatJoinNothingFollowTheOrderOfTheStops() {
        Way[] w = street();
        Node a = platformAt(0, "A");
        Node b = platformAt(2, "B");
        Node c = platformAt(4, "C");
        Node d = platformAt(5, "D");
        Node e = platformAt(7, "E");
        Node f = platformAt(9, "F");
        Relation r = route(List.of(a, b, c, d, e, f), w[4], w[5]);

        UnplacedStopWays.Result result = run(r);
        assertEquals(List.of(w[0], w[2], w[4], w[5], w[7], w[9]), ways(result.members()));
        assertEquals(List.of(w[0], w[2]), result.inOrder());
        assertEquals(List.of(w[7], w[9]), result.atEnd());
        assertEquals(4, result.added());
        // the stops stay first, in their order
        assertEquals(List.of(a, b, c, d, e, f), result.members().subList(0, 6).stream()
            .map(RelationMember::getMember).toList());
    }

    /** The route has w0 w1 and w8 w9 with a gap between; the stop between goes into the gap, not at the end. */
    @Test
    void aWayForAStopBetweenPlacedStopsGoesIntoTheGapBetweenThem() {
        Way[] w = street();
        Node a = platformAt(0, "A");
        Node m = platformAt(5, "Middle");
        Node f = platformAt(9, "F");
        Relation r = route(List.of(a, m, f), w[0], w[1], w[8], w[9]);

        assertEquals(List.of(w[0], w[1], w[5], w[8], w[9]), ways(run(r).members()));

        UnplacedStopWays.Placement pl = preview(r, m);
        assertEquals(UnplacedStopWays.Kind.IN_ORDER, pl.kind());
        assertEquals(1, pl.pathWay()); // after w1, the way before the gap
    }

    @Test
    void previewOfAWayBeforeEveryPlacedStop() {
        Way[] w = street();
        Node a = platformAt(0, "A");
        Node c = platformAt(4, "C");
        Relation r = route(List.of(a, c), w[4]);

        UnplacedStopWays.Placement pl = preview(r, a);
        assertEquals(UnplacedStopWays.Kind.IN_ORDER, pl.kind());
        assertEquals(-1, pl.pathWay());
        assertSame(c, pl.next().stop().primitive());
    }

    @Test
    void routeWithoutWaysGetsTheWaysInStopOrder() {
        Node a = node(0, 0);
        Node b = node(0.001, 0);
        Node c = node(0.002, 0);
        Way ab = way(a, b);
        Way bc = way(b, c);
        Node p1 = platform(0.0005, 0.00005, "One");
        Node p2 = platform(0.0015, 0.00005, "Two");
        Relation r = route(List.of(p1, p2));

        UnplacedStopWays.Result result = run(r);
        assertEquals(List.of(ab, bc), ways(result.members()));
        assertEquals(4, result.members().size());
    }

    @Test
    void candidatesAreSuitableWaysNearestFirst() {
        Node a = node(0, 0);
        Node b = node(0.001, 0);
        Node c = node(0, 0.0001);
        Node d = node(0.001, 0.0001);
        Way near = way(a, b);
        Way further = way(c, d);
        Way footway = way(node(0, 0.00003), node(0.001, 0.00003));
        footway.put("highway", "footway");
        Node p = platform(0.0005, 0.00002, "P"); // ~2 m from near, ~9 m from further
        Relation r = route(List.of(p));
        List<StopWayFinder.Candidate> found = StopWayFinder.candidates(r, r.getMember(0), 10);
        assertEquals(List.of(near, further), found.stream().map(StopWayFinder.Candidate::way).toList());
        assertTrue(found.get(0).distanceMetres() < 3);
    }
    /** The preview of the selected stop, as the route editor shows it. */
    private UnplacedStopWays.Placement preview(Relation r, Node stop) {
        Trip trip = PtNetwork.build(List.of(r)).trip(r);
        StopVisit v = trip.visits().stream().filter(x -> x.stop().primitive() == stop).findFirst().orElseThrow();
        assertFalse(v.placed());
        return UnplacedStopWays.preview(trip, v, StopWayFinder.find(r, r.getMember(v.memberIndex())));
    }

    @Test
    void previewSaysWhereTheWayGoesAndBetweenWhichStops() {
        Node a = stopPosition(0, "A");
        Node b = node(0.001, 0);
        Node c = node(0.002, 0);
        Node d = stopPosition(0.003, "D");
        Way ab = way(a, b);
        Way bc = way(b, c);
        Way cd = way(c, d);
        Node p = platform(0.0015, 0.00005, "Between");
        Relation r = route(List.of(a, p, d), ab, cd);

        UnplacedStopWays.Placement pl = preview(r, p);
        assertEquals(UnplacedStopWays.Kind.AFTER, pl.kind());
        assertSame(bc, pl.way());
        assertEquals(0, pl.pathWay()); // right after ab, so it becomes way 2 of 3
        assertSame(a, pl.previous().stop().primitive());
        assertSame(d, pl.next().stop().primitive());
    }

    @Test
    void previewOfAWayJoiningWhereTheRouteEnters() {
        Node x = node(-0.001, 0);
        Node a = node(0, 0);
        Node b = stopPosition(0.001, "B");
        way(x, a);
        Way ab = way(a, b);
        Node p = platform(-0.0005, 0.00005, "Before");
        Relation r = route(List.of(p, b), ab);

        UnplacedStopWays.Placement pl = preview(r, p);
        assertEquals(UnplacedStopWays.Kind.BEFORE, pl.kind());
        assertEquals(0, pl.pathWay());
        assertEquals(null, pl.previous());
    }

    @Test
    void previewOfAnUnconnectedWay() {
        Node a = stopPosition(0, "A");
        Way ab = way(a, node(0.001, 0));
        way(node(0.01, 0.01), node(0.011, 0.01));
        Node p = platform(0.0105, 0.01005, "Elsewhere");
        Relation r = route(List.of(a, p), ab);

        assertEquals(UnplacedStopWays.Kind.AT_END, preview(r, p).kind());
    }

    /** The stop lies on cd, which the route uses, but it is listed before A: it is listed in the wrong place. */
    @Test
    void previewOfAStopListedInTheWrongPlace() {
        Node a = stopPosition(0, "A");
        Node b = stopPosition(0.001, "B");
        Node c = node(0.002, 0);
        Node d = node(0.003, 0);
        Way ab = way(a, b);
        Way bc = way(b, c);
        Way cd = way(c, d);
        Node p = platform(0.0025, 0.00005, "Late");
        Relation r = route(List.of(p, a, b), ab, bc, cd);

        UnplacedStopWays.Placement pl = preview(r, p);
        assertEquals(UnplacedStopWays.Kind.IN_ROUTE_ELSEWHERE, pl.kind());
        assertSame(cd, pl.way());
        assertEquals(2, pl.pathWay());
    }
}
