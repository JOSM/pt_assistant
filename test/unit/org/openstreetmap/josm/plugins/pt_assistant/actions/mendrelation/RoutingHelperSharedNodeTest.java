// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/**
 * The white way and the next way of the route (the grey one) share a node, but are not joined end to end: the
 * white way runs on past where the grey one starts, or the grey way passes through the white way's end. The helper
 * splits both there and keeps the parts the route uses, instead of proposing detours (recording of 2026-12-13,
 * 14:23 and 24:59).
 *
 * <pre>
 *                Y ---- Z      next way N = Y-Z
 *                |
 *   A ---- B ---- C ---- D     previous way P = A-B, white way W = B-C-D
 *                |
 *                X             grey way G = X-C-Y
 * </pre>
 */
@BasicPreferences
@Projection
class RoutingHelperSharedNodeTest {
    private final DataSet ds = new DataSet();
    private final Node a = node(50.0, 4.0);
    private final Node b = node(50.0, 4.001);
    private final Node c = node(50.0, 4.002);
    private final Node d = node(50.0, 4.003);
    private final Node x = node(49.999, 4.002);
    private final Node y = node(50.001, 4.002);
    private final Node z = node(50.001, 4.003);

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

    @Test
    void findsTheNodeWhereTheyMeet() {
        Way white = way(b, c, d);
        Way grey = way(x, c, y);
        assertSame(c, PublicTransportMendRelationAction.sharedJoinNode(white, grey, b));
        // joined end to end already: nothing to split
        assertNull(PublicTransportMendRelationAction.sharedJoinNode(way(b, c), way(c, y), b));
        assertNull(PublicTransportMendRelationAction.sharedJoinNode(white, way(y, z), b));
    }

    @Test
    void splitsBothWaysAndKeepsThePartsTheRouteUses() throws Exception {
        Way prev = way(a, b);
        Way white = way(b, c, d);
        Way grey = way(x, c, y);
        Way next = way(y, z);
        Relation route = RoutingHelperHarness.busRoute(ds, prev, white, grey, next);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.currentNode = b;

        assertTrue(h.joinAtSharedNode(1, 2));

        List<Way> ways = StopLegConnector.routeWays(h.members);
        assertEquals(4, ways.size(), "still four ways: " + ways);
        assertSame(prev, ways.get(0));
        assertEquals(List.of(b, c), ways.get(1).getNodes(), "the white way up to where they meet");
        assertEquals(List.of(c, y), ways.get(2).getNodes(), "the grey way on towards the next way");
        assertSame(next, ways.get(3));
    }

    @Test
    void theWalkGoesOnWithoutProposals() throws Exception {
        Way prev = way(a, b);
        Way white = way(b, c, d);
        Way grey = way(x, c, y);
        Way next = way(y, z);
        Relation route = RoutingHelperHarness.busRoute(ds, prev, white, grey, next);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);

        h.callNextWay(0);

        List<Way> ways = StopLegConnector.routeWays(h.members);
        assertEquals(List.of(a, b), ways.get(0).getNodes());
        assertEquals(List.of(b, c), ways.get(1).getNodes());
        assertEquals(List.of(c, y), ways.get(2).getNodes());
        assertEquals(List.of(y, z), ways.get(3).getNodes());
        assertTrue(h.multiWayProposals.isEmpty(), "nothing to choose: " + h.multiWayProposals);
        assertFalse(ways.stream().anyMatch(w -> w.containsNode(d) || w.containsNode(x)), "the leftovers are out");
    }

    /** The relation, the editor and the helper list the same ways after a split, whichever part is kept. */
    private void assertInStep(RoutingHelperHarness h, Relation route, List<List<Node>> expected) {
        assertEquals(expected, StopLegConnector.routeWays(h.members).stream().map(Way::getNodes).toList(), "helper");
        assertEquals(h.memberIds(), h.editorIds(), "editor");
        assertEquals(h.memberIds(), route.getMembers().stream().map(m -> m.getMember().getUniqueId()).toList(),
            "relation");
        assertEquals(0, h.conflicts, "the editor would ask to create a conflict");
    }

    /** At 31:18 of the recording of 2026-12-26 the part that was not kept stayed in the editor. */
    @Test
    void theEditorListsOnlyThePartsThatAreKept() throws Exception {
        Node far = node(50.0, 4.006);
        // the kept part of the white way is once the longest one, which stays the original way, and once a new way
        for (List<Node> white : List.of(List.of(b, c, d), List.of(b, c, d, far))) {
            Way prev = way(a, b);
            Way whiteWay = way(white.toArray(Node[]::new));
            Way grey = way(x, c, y);
            Way next = way(y, z);
            Relation route = RoutingHelperHarness.busRoute(ds, prev, whiteWay, grey, next);
            RoutingHelperHarness h = RoutingHelperHarness.on(route);
            h.currentNode = b;

            assertTrue(h.joinAtSharedNode(1, 2));

            assertInStep(h, route, List.of(List.of(a, b), List.of(b, c), List.of(c, y), List.of(y, z)));
        }
    }

    /** At 17:04 the kept part was in the editor twice: only the white way had to be split. */
    @Test
    void theEditorListsTheKeptPartOnce() throws Exception {
        for (boolean longLeftover : new boolean[] {false, true}) {
            Node far = node(50.0, 4.003 + 0.003);
            Way prev = way(a, b);
            Way white = longLeftover ? way(b, c, d, far) : way(b, c, d);
            Way next = way(c, y);
            Relation route = RoutingHelperHarness.busRoute(ds, prev, white, next);
            RoutingHelperHarness h = RoutingHelperHarness.on(route);
            h.currentNode = b;

            assertTrue(h.joinAtSharedNode(1, 2));

            assertInStep(h, route, List.of(List.of(a, b), List.of(b, c), List.of(c, y)));
        }
    }

    /**
     * At 35:54 of the recording of 2026-12-27 20:40 the route turned onto a crossing way and left it again before its
     * end. The other part of that way ended nearer to the next way of the route, and was kept.
     */
    @Test
    void keepsThePartThatTheNextWayStartsOnEvenIfItRunsOnFurther() throws Exception {
        Node far = node(50.0, 4.010);
        Way prev = way(x, c);
        Way crossing = way(b, c, d, far);
        Way next = way(d, z);
        Relation route = RoutingHelperHarness.busRoute(ds, way(a, x), prev, crossing, next);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);

        h.callNextWay(0);

        assertInStep(h, route, List.of(List.of(a, x), List.of(x, c), List.of(c, d), List.of(d, z)));
    }
}
