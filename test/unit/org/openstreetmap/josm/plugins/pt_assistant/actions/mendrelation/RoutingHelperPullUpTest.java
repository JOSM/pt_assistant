// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.HelperJournal.Kind;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.HelperJournal.Verbosity;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.PublicTransportMendRelationAction.PullUp;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/**
 * The route has the right ways, only not in the order they are driven: the white way does not touch the member
 * after it, but a way further down the list does. The helper offers to move that way up, with the ways joined to
 * it, ahead of any road that is not in the route yet. Sorting the members below the white way by hand did the same.
 * It only offers the move when something shows that it is right: the stops are then served in the order they are
 * listed, or the gap is closed altogether.
 *
 * <pre>
 *   A ---- B ---- C ---- D ---- E          Y ---- Z
 *     first   second  third  fourth          far
 * </pre>
 */
@BasicPreferences
@Projection
class RoutingHelperPullUpTest {
    private final DataSet ds = new DataSet();
    private final Node a = node(50.0, 4.0);
    private final Node b = node(50.0, 4.001);
    private final Node c = node(50.0, 4.002);
    private final Node d = node(50.0, 4.003);
    private final Node e = node(50.0, 4.004);
    private final Node x = node(49.999, 4.001);
    private final Node y = node(50.01, 4.01);
    private final Node z = node(50.01, 4.011);

    private Node node(double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(String name, Node... nodes) {
        Way w = new Way();
        w.setNodes(List.of(nodes));
        w.put("highway", "residential");
        w.put("name", name);
        ds.addPrimitive(w);
        return w;
    }

    /** A bus stop some ten metres beside the middle of the way between the two nodes. */
    private Node stopAt(Node from, Node to) {
        Node stop = node((from.lat() + to.lat()) / 2 + 0.0001, (from.lon() + to.lon()) / 2);
        stop.put("highway", "bus_stop");
        stop.put("public_transport", "platform");
        return stop;
    }

    /** A bus route with the stops first, in the order given, then the ways. */
    private Relation route(List<Node> stops, Way... ways) {
        Relation route = RoutingHelperHarness.busRoute(ds, ways);
        for (int i = 0; i < stops.size(); i++) {
            route.addMember(i, new RelationMember("platform", stops.get(i)));
        }
        return route;
    }

    @Test
    void offersTheMoveFirstWhenItClosesTheGap() throws Exception {
        Way first = way("First", a, b);
        Way second = way("Second", b, c);
        Way third = way("Third", c, d);
        Relation route = RoutingHelperHarness.busRoute(ds, first, third, second);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);

        h.callNextWay(0);

        assertEquals(List.of(first, third, second), StopLegConnector.routeWays(h.members), "nothing moves unasked");
        assertEquals(List.of(second), h.multiWayProposals.get(0), "the move is the first choice");
        assertTrue(h.journal().entries().isEmpty(), "an offer is no change: " + h.journal().text());

        h.getNextWayAfterSelection(List.of(second));

        assertEquals(List.of(first, second, third), StopLegConnector.routeWays(h.members));
        assertEquals(h.members.size(), h.memberTableModel.getRowCount());
        for (int i = 0; i < h.members.size(); i++) {
            assertEquals(h.members.get(i), h.memberTableModel.getValue(i), "the editor's list shows the same");
        }
        assertEquals(1, h.journal().total(Kind.REORDERED));
        assertEquals(0, h.journal().total(Kind.ADDED), "the way was moved, not added");
        assertTrue(h.journal().entries().isEmpty(), "the mapper chose the move: it is counted, not told");
    }

    @Test
    void offersTheMoveWhenTheStopsAreThenServedInTheOrderTheyAreListed() throws Exception {
        Way first = way("First", a, b);
        Way second = way("Second", b, c);
        Way third = way("Third", c, d);
        Way far = way("Far", y, z);
        Relation route = route(List.of(stopAt(b, c), stopAt(y, z)), first, far, second, third);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.explain = Verbosity.DETAILED;

        PullUp move = h.findPullUp(2, 3);

        assertNotNull(move, h.journal().text());
        assertEquals(List.of(second, third), move.ways(), "with the way joined to it");
        assertEquals(1, h.stopOrderFaults(List.of(first, far, second, third)));
        assertEquals(0, h.stopOrderFaults(List.of(first, second, third, far)));

        h.applyPullUp(2, move);

        assertEquals(List.of(first, second, third, far), StopLegConnector.routeWays(h.members));
        assertEquals("platform", h.members.get(0).getRole(), "the stops stay where they are");
        assertEquals(2, h.journal().total(Kind.REORDERED));
        assertFalse(h.journal().text().contains("Moved"), "the mapper chose the move: no line for it");
    }

    @Test
    void doesNotOfferAMoveThatNothingSpeaksFor() throws Exception {
        Way first = way("First", a, b);
        Way second = way("Second", b, c);
        Relation route = RoutingHelperHarness.busRoute(ds, first, way("Far", y, z), second);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.explain = Verbosity.DETAILED;

        assertNull(h.findPullUp(0, 1), "no stops to go by, and the gap to the next member stays");

        assertTrue(h.journal().text().contains("moving it up is not offered"), h.journal().text());
    }

    @Test
    void doesNotOfferAMoveThatPutsTheStopsOutOfOrder() throws Exception {
        Way first = way("First", a, b);
        Way second = way("Second", b, c);
        Way far = way("Far", y, z);
        // the route goes to the far way first and comes back to this junction later
        Relation route = route(List.of(stopAt(y, z), stopAt(b, c)), first, far, second);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);

        assertNull(h.findPullUp(2, 3));
    }

    @Test
    void leavesTheOrderAloneWhenTheNextMemberTouchesTheWhiteWay() throws Exception {
        Way first = way("First", a, b);
        Way second = way("Second", b, c);
        Way side = way("Side", b, x);
        Relation route = RoutingHelperHarness.busRoute(ds, first, second, way("Far", y, z), side);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);

        assertNull(h.findPullUp(0, 1));
    }

    @Test
    void doesNotGuessWhenWaysFurtherDownTouchTheWhiteWayAtDifferentNodes() throws Exception {
        // the white way is the first member: the route may leave it at either end
        Way white = way("White", b, c);
        Way far = way("Far", y, z);
        Way atB = way("At B", a, b);
        Way atC = way("At C", c, d);
        Relation route = route(List.of(stopAt(c, d), stopAt(y, z)), white, far, atB, atC);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);

        assertNull(h.findPullUp(2, 3));
    }

    @Test
    void takesTheWayAtTheEndWhereTheRouteLeavesTheWhiteWay() throws Exception {
        Way first = way("First", a, b);
        Way white = way("White", b, c);
        Way far = way("Far", y, z);
        Way back = way("Back", b, x);
        Way on = way("On", c, d);
        Relation route = route(List.of(stopAt(c, d), stopAt(y, z)), first, white, far, back, on);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);

        PullUp move = h.findPullUp(3, 4);

        assertNotNull(move);
        assertEquals(List.of(on), move.ways(), "the way at the end the route came in by is not the continuation");
    }
}
