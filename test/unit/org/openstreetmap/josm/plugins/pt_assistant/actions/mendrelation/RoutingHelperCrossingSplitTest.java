// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;

/**
 * Synthetic crossing where the part of the crossing way that the route turns into is the <em>shorter</em> part.
 * JOSM keeps the original way object for the longer part when splitting, so the original (leftover) way object
 * must not stay behind in the relation in place of the chosen part.
 */
class RoutingHelperCrossingSplitTest {
    private DataSet ds;
    private Node junction;
    private Node bEnd;
    private Way a;
    private Way b;
    private Way c;

    @BeforeEach
    void build() throws Exception {
        RoutingHelperHarness.load(RoutingHelperHarness.MANAGUA_RUTA_6); // sets up preferences and projection
        ds = new DataSet();
        Node a0 = node(0, -0.004);
        Node a1 = node(0, -0.002);
        junction = node(0, 0);
        Node a3 = node(0, 0.002);
        Node a4 = node(0, 0.004);
        a = way("Main Street", a0, a1, junction, a3, a4);
        Node b0 = node(0.005, 0);
        Node b1 = node(0.004, 0);
        Node b2 = node(0.003, 0);
        Node b3 = node(0.002, 0);
        Node b4 = node(0.001, 0);
        bEnd = node(-0.001, 0);
        // b runs south and crosses a at an interior node; the part south of the junction is the short one
        b = way("Side Street", b0, b1, b2, b3, b4, junction, bEnd);
        Node cEnd = node(-0.003, 0);
        c = way("Next Street", bEnd, cEnd);
        for (Way w : List.of(a, b, c)) {
            w.put("oneway", "yes");
        }
    }

    private Node node(double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(String name, Node... nodes) {
        Way w = new Way();
        w.setNodes(List.of(nodes));
        w.put("highway", "tertiary");
        w.put("name", name);
        w.put("oneway", "yes");
        ds.addPrimitive(w);
        return w;
    }

    private static void assertContiguousWithoutLeftovers(List<Way> members, Node junction, Way a, Way b) {
        assertEquals(3, members.size(), "members: " + members);
        assertEquals(junction, members.get(0).lastNode(), "first way must end at the junction");
        assertFalse(members.get(0).getNodes().contains(a.lastNode()) && members.get(0).getNodesCount() > 3,
                "the part of Main Street beyond the junction stayed in the relation");
        assertEquals(junction, members.get(1).firstNode(), "the turn must start at the junction");
        assertEquals(2, members.get(1).getNodesCount(), "the long northern part of Side Street stayed in the relation");
        assertEquals("Side Street", members.get(1).get("name"));
        assertEquals(members.get(1).lastNode(), members.get(2).firstNode());
    }

    @Test
    void selectionKeepsTheShortPartOfTheCrossingWayAndNotTheOriginalLongPart() throws Exception {
        Relation route = RoutingHelperHarness.busRoute(ds, a, b, c);
        RoutingHelperHarness helper = RoutingHelperHarness.on(route);
        helper.callNextWay(0);

        // a single sensible continuation is handed over as a one-way path instead of a choice
        List<Way> choice = !helper.proposals.isEmpty() ? helper.proposals.get(0) : helper.multiWayProposals.get(0);
        Way first = choice.get(0);
        assertEquals(junction, first.firstNode());
        assertEquals(bEnd, first.lastNode());

        helper.getNextWayAfterSelection(choice);

        assertContiguousWithoutLeftovers(helper.members.stream().map(m -> m.getWay()).toList(), junction, a, b);
    }

    @Test
    void optionEightKeepsTheShortPartOfTheCrossingWayAndNotTheOriginalLongPart() throws Exception {
        Relation route = RoutingHelperHarness.busRoute(ds, a, b, c);
        RoutingHelperHarness helper = RoutingHelperHarness.on(route);
        helper.callNextWay(0);
        Way turn = helper.backtrackVariants(a, junction).stream()
                .filter(w -> w.firstNode().equals(junction)).findFirst().orElseThrow();
        helper.currentNode = junction;
        helper.previousCurrentNode = a.lastNode();
        helper.applyBacktrackChoice(turn);

        assertContiguousWithoutLeftovers(helper.members.stream().map(m -> m.getWay()).toList(), junction, a, b);
    }

    /** A way before the white way, so that "the part connected to the previous way" is meaningful. */
    private Way previousWay() {
        Node start = node(0, -0.008);
        Way p = way("Previous Street", start, a.firstNode());
        return p;
    }

    private static void assertKeepsOnlyThePartsConnectedToThePreviousWay(List<Way> members, Way previous,
            Node junction) {
        assertEquals(4, members.size(), "members: " + members);
        assertEquals(previous, members.get(0));
        Way white = members.get(1);
        assertTrue(white.isFirstLastNode(previous.lastNode()),
                "the kept part of Main Street is not the one connected to the previous way");
        assertEquals(junction, white.lastNode());
        assertEquals(3, white.getNodesCount());
        assertEquals(junction, members.get(2).firstNode());
        assertEquals(2, members.get(2).getNodesCount());
        assertEquals(1, members.stream().filter(m -> "Main Street".equals(m.get("name"))).count(),
                "both parts of Main Street are in the relation");
        assertEquals(1, members.stream().filter(m -> "Side Street".equals(m.get("name"))).count(),
                "both parts of Side Street are in the relation");
    }

    @Test
    void selectionKeepsThePartOfTheWhiteWayThatIsConnectedToThePreviousWayEvenIfTheExitNodeIsUnclear()
            throws Exception {
        Way previous = previousWay();
        Relation route = RoutingHelperHarness.busRoute(ds, previous, a, b, c);
        RoutingHelperHarness helper = RoutingHelperHarness.on(route);
        helper.currentIndex = 1;
        helper.callNextWay(1);
        List<Way> choice = !helper.proposals.isEmpty() ? helper.proposals.get(0) : helper.multiWayProposals.get(0);
        // when the helper lost track of which end of the white way is the exit, the previous way still decides
        helper.currentNode = a.firstNode();
        helper.getNextWayAfterSelection(choice);

        assertKeepsOnlyThePartsConnectedToThePreviousWay(
                helper.members.stream().map(m -> m.getWay()).toList(), previous, junction);
    }

    @Test
    void optionEightKeepsThePartOfTheWhiteWayThatIsConnectedToThePreviousWayEvenIfTheExitNodeIsUnclear()
            throws Exception {
        Way previous = previousWay();
        Relation route = RoutingHelperHarness.busRoute(ds, previous, a, b, c);
        RoutingHelperHarness helper = RoutingHelperHarness.on(route);
        helper.currentIndex = 1;
        helper.callNextWay(1);
        Way turn = helper.backtrackVariants(a, junction).stream()
                .filter(w -> w.firstNode().equals(junction)).findFirst().orElseThrow();
        helper.currentNode = junction;
        helper.previousCurrentNode = a.firstNode();
        helper.applyBacktrackChoice(turn);

        assertKeepsOnlyThePartsConnectedToThePreviousWay(
                helper.members.stream().map(m -> m.getWay()).toList(), previous, junction);
    }
}
