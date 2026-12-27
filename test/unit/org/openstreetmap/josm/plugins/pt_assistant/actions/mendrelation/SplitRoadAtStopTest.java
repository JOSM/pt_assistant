// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.DataSource;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/**
 * Stops next to the place where a road is split: the vehicle arrives on one way and departs on the other. The road goes
 * from west to east over a, b, c and d; the stops are south of it, on the right of a bus that goes east.
 */
@BasicPreferences
@Projection
class SplitRoadAtStopTest {
    private final DataSet ds = new DataSet();
    private final Node a = node(50.0, 4.000);
    private final Node b = node(50.0, 4.002);
    private final Node c = node(50.0, 4.004);
    private final Node d = node(50.0, 4.006);
    private final Node e = node(50.0, 4.008);
    private final Way ab = way(a, b);
    private final Way bc = way(b, c);
    private final Way cd = way(c, d);
    private final Way de = way(d, e);
    private final RelationMember atB = stop(4.002);
    private final RelationMember atC = stop(4.004);
    private final RelationMember atD = stop(4.006);

    SplitRoadAtStopTest() {
        ds.addDataSource(new DataSource(new Bounds(49.9, 3.9, 50.1, 4.1), "test"));
    }

    private Node node(double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(Node... nodes) {
        Way way = new Way();
        way.setNodes(List.of(nodes));
        way.put("highway", "tertiary");
        ds.addPrimitive(way);
        return way;
    }

    private RelationMember stop(double lon) {
        Node stop = node(49.99995, lon);
        stop.put("highway", "bus_stop");
        stop.put("public_transport", "platform");
        return new RelationMember("platform", stop);
    }

    private Relation route(RelationMember... stops) {
        Relation route = RoutingHelperHarness.busRoute(ds);
        for (int i = 0; i < stops.length; i++) {
            route.addMember(i, stops[i]);
        }
        return route;
    }

    private static List<Way> planned(Relation route) {
        return StopLegConnector.plan(route, null).chain();
    }

    @Test
    void bothWaysBelongToTheStopWithoutAsking() {
        Relation route = route(atB, atC, atD);
        assertTrue(StopWayFinder.goesOnAs(route, ab, bc));
        assertFalse(StopWayFinder.goesOnAs(route, ab, cd));
        assertEquals(List.of(), StopLegConnector.doubtfulStops(route, route.getMembers(), null));
        assertEquals(List.of(bc, cd), planned(route), "from the first stop to the last, and both ways of the one between");
    }

    @Test
    void theOtherWayRoundItStartsAndEndsOnTheOtherWays() {
        // north of the road: on the right of a bus that goes west
        for (RelationMember m : List.of(atB, atC, atD)) {
            m.getNode().setCoor(new LatLon(50.00005, m.getNode().lon()));
        }
        assertEquals(List.of(cd, bc), planned(route(atD, atC, atB)));
    }

    @Test
    void aRouteWithoutWaysGetsTheRightEnds() throws Exception {
        RoutingHelperHarness h = RoutingHelperHarness.on(route(atB, atD));
        List<Way> seeded = h.seedWaysAsking();
        assertTrue(h.askedStops.isEmpty());
        assertEquals(List.of(bc, cd), seeded);
    }

    @Test
    void theStopPositionAndThePlatformAreOneStop() {
        Node position = c;
        position.put("public_transport", "stop_position");
        position.put("bus", "yes");
        Relation route = route(atB, new RelationMember("stop", position), atC, atD);
        assertEquals(List.of(), StopLegConnector.doubtfulStops(route, route.getMembers(), null));
        assertEquals(List.of(bc, cd), planned(route));
    }

    @Test
    void anotherRoadIsStillAskedAbout() {
        Way side = way(c, node(49.999, 4.006));
        Relation route = route(atB, atC, atD);
        assertFalse(StopWayFinder.goesOnAs(route, bc, cd), "the vehicle can turn off there");
        List<StopLegConnector.StopDoubt> doubts = StopLegConnector.doubtfulStops(route, route.getMembers(), null);
        assertEquals(1, doubts.size());
        assertSame(atC.getMember(), doubts.get(0).member().getMember());
        assertTrue(doubts.get(0).candidates().stream().anyMatch(road -> road.way() == side));
    }

    @Test
    void withAnotherRoadNearAllWaysAreOffered() {
        Way other = way(node(49.99990, 4.0035), node(49.99990, 4.0045));
        Relation route = route(atB, atC, atD);
        List<StopLegConnector.StopDoubt> doubts = StopLegConnector.doubtfulStops(route, route.getMembers(), null);
        assertEquals(1, doubts.size());
        assertEquals(Set.of(other, bc, cd), doubts.get(0).candidates().stream().map(StopWayFinder.Candidate::way)
            .collect(Collectors.toSet()));
    }
}
