// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/**
 * At 9:30 of the recording of 2026-12-28 11:28 the helper had reached the last stop, and went on proposing ways, to get
 * to a way of a stop halfway the route that was left at the end of the member list.
 *
 * <pre>
 *   A ---- B ---- C ---- D ---- E      stops at A, C and D; the road goes on to E
 *            X--Y                      the way that was left over
 * </pre>
 */
@BasicPreferences
@Projection
class RoutingHelperLastStopTest {
    private final DataSet ds = new DataSet();
    private final Node a = node(50.0, 4.0);
    private final Node b = node(50.0, 4.004);
    private final Node c = node(50.0, 4.008);
    private final Node d = node(50.0, 4.012);
    private final Way first = way(a, b);
    private final Way second = way(b, c);
    private final Way third = way(c, d);
    private final Way on = way(d, node(50.0, 4.016));
    private final Way left = way(node(49.998, 4.004), node(49.998, 4.005));

    private Node node(double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(Node... nodes) {
        Way w = new Way();
        w.setNodes(List.of(nodes));
        w.put("highway", "residential");
        ds.addPrimitive(w);
        return w;
    }

    private RoutingHelperHarness helper(double[] stops, Way... ways) throws Exception {
        Relation route = RoutingHelperHarness.busRoute(ds, ways);
        List<RelationMember> members = new ArrayList<>();
        for (double lon : stops) {
            Node stop = node(49.99995, lon);
            stop.put("public_transport", "platform");
            stop.put("highway", "bus_stop");
            stop.put("name", "Stop " + lon);
            members.add(new RelationMember("platform", stop));
        }
        members.addAll(route.getMembers());
        route.setMembers(members);
        return RoutingHelperHarness.on(route);
    }

    @Test
    void stopsAtTheLastStopWhenOnlyALeftOverWayFollows() throws Exception {
        RoutingHelperHarness h = helper(new double[] {4.001, 4.007, 4.011}, first, second, third, left);
        h.callNextWay(0);
        assertTrue(h.journal().isFinished(), h.journal().text());
        assertTrue(h.journal().text().contains("last stop, Stop 4.011"), h.journal().text());
        assertEquals(List.of(first, second, third, left), StopLegConnector.routeWays(h.members), "nothing was removed");
        assertTrue(h.proposals.isEmpty() && h.multiWayProposals.isEmpty());
    }

    /** The route passes its last stop on its way to the others. */
    @Test
    void goesOnWhenTheStopBeforeTheLastWasNotReached() throws Exception {
        Way far = way(node(49.998, 4.0), node(49.998, 4.003));
        RoutingHelperHarness h = helper(new double[] {4.001, 4.0142, 4.011}, first, second, third, far);
        h.callNextWay(0);
        assertFalse(h.journal().isFinished(), h.journal().text());
    }

    @Test
    void goesOnWhenTheWayThatFollowsIsBesideTheLastStop() throws Exception {
        RoutingHelperHarness h = helper(new double[] {4.001, 4.007, 4.011}, first, second, left, third);
        h.callNextWay(0);
        assertFalse(h.journal().isFinished(), h.journal().text());
        assertFalse(on.isDeleted());
    }
}
