// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.HelperJournal.Kind;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/**
 * The route has the right ways, only not in the order they are driven: the white way does not touch the member
 * after it, but a way further down the list does. The helper brings that way up, with the ways joined to it,
 * instead of searching for roads to fill a gap that is not there. Sorting the members below the white way by hand
 * did the same.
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

    @Test
    void bringsUpTheWayThatTouchesTheWhiteWayWithTheWaysJoinedToIt() throws Exception {
        Way first = way("First", a, b);
        Way second = way("Second", b, c);
        Way third = way("Third", c, d);
        Way fourth = way("Fourth", d, e);
        Way far = way("Far", y, z);
        Relation route = RoutingHelperHarness.busRoute(ds, first, far, second, third, fourth);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);

        assertTrue(h.pullUpConnectedMembers(0, 1));

        assertEquals(List.of(first, second, third, fourth, far), StopLegConnector.routeWays(h.members));
        assertEquals(h.members.size(), h.memberTableModel.getRowCount());
        for (int i = 0; i < h.members.size(); i++) {
            assertEquals(h.members.get(i), h.memberTableModel.getValue(i), "the editor's list shows the same");
        }
        assertEquals(3, h.journal().total(Kind.REORDERED));
        assertTrue(h.journal().text().contains("Moved 3 ways (Second, Third, Fourth) up from member 3, to right after First"),
            h.journal().text());
        assertEquals(1, h.bubbles.size(), h.bubbles.toString());
    }

    @Test
    void theWalkUsesItInsteadOfProposingRoads() throws Exception {
        Way first = way("First", a, b);
        Way second = way("Second", b, c);
        Way third = way("Third", c, d);
        Way tail = way("Tail", d, e);
        Relation route = RoutingHelperHarness.busRoute(ds, first, third, second, tail);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);

        h.callNextWay(0);

        assertEquals(List.of(first, second, third, tail), StopLegConnector.routeWays(h.members));
        assertTrue(h.proposals.isEmpty() && h.multiWayProposals.isEmpty(), "nothing to choose");
    }

    @Test
    void leavesTheOrderAloneWhenTheNextMemberTouchesTheWhiteWay() throws Exception {
        Way first = way("First", a, b);
        Way second = way("Second", b, c);
        Way side = way("Side", b, x);
        Relation route = RoutingHelperHarness.busRoute(ds, first, second, way("Far", y, z), side);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);

        assertFalse(h.pullUpConnectedMembers(0, 1));

        assertTrue(h.journal().entries().isEmpty());
    }

    @Test
    void doesNotGuessWhenWaysFurtherDownTouchTheWhiteWayAtDifferentNodes() throws Exception {
        // the white way is the first member: the route may leave it at either end
        Way white = way("White", b, c);
        Way far = way("Far", y, z);
        Way atB = way("At B", a, b);
        Way atC = way("At C", c, d);
        Relation route = RoutingHelperHarness.busRoute(ds, white, far, atB, atC);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);

        assertFalse(h.pullUpConnectedMembers(0, 1));

        assertEquals(List.of(white, far, atB, atC), StopLegConnector.routeWays(h.members));
    }

    @Test
    void takesTheWayAtTheEndWhereTheRouteLeavesTheWhiteWay() throws Exception {
        Way first = way("First", a, b);
        Way white = way("White", b, c);
        Way far = way("Far", y, z);
        Way back = way("Back", b, x);
        Way on = way("On", c, d);
        Relation route = RoutingHelperHarness.busRoute(ds, first, white, far, back, on);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);

        assertTrue(h.pullUpConnectedMembers(1, 2));

        assertEquals(List.of(first, white, on, far, back), StopLegConnector.routeWays(h.members),
            "the way at the end the route came in by is not the continuation");
    }
}
