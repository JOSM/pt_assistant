// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.RoutingHelperHarness.MANAGUA_RUTA_6;
import static org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.RoutingHelperHarness.busRoute;
import static org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.RoutingHelperHarness.load;
import static org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.RoutingHelperHarness.node;
import static org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.RoutingHelperHarness.on;
import static org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.RoutingHelperHarness.way;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;

/**
 * Managua Ruta 6: the bus travels east along the oneway Pista Heroes de la Insurreccion (way 1428111193) and turns
 * right (south) into the oneway 25a Avenida S.O. (way 242667072). The two ways cross at node 13129240188, which
 * is an interior node of both, so the route relation has two ways that do not join on their end nodes.
 * The routing helper has to propose the turn, splitting both ways at the junction.
 */
class RoutingHelperManaguaRuta6Test {
    private static final long PISTA = 1428111193L;
    private static final long PISTA_BEFORE = 1428111182L;
    private static final long AVENIDA = 242667072L;
    private static final long AVENIDA_AFTER = 193705310L;
    private static final long PISTA_EAST = 1430789532L;
    private static final long JUNCTION = 13129240188L;

    private DataSet ds;
    private Node junction;
    private Way pista;
    private Way avenida;

    @BeforeEach
    void loadData() throws Exception {
        ds = load(MANAGUA_RUTA_6);
        junction = node(ds, JUNCTION);
        pista = way(ds, PISTA);
        avenida = way(ds, AVENIDA);
    }

    private static List<Long> ids(List<Way> ways) {
        return ways.stream().map(Way::getUniqueId).toList();
    }

    @Test
    void theTestDataHasTwoWaysThatCrossWithoutSharingAnEndNode() {
        assertTrue(pista.isInnerNode(junction));
        assertTrue(avenida.isInnerNode(junction));
        assertEquals(0, org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils
                .findNumberOfCommonFirstLastNodes(pista, avenida));
    }

    @Test
    void doesNotTreatTwoCrossingWaysAsConnected() throws Exception {
        RoutingHelperHarness helper = on(busRoute(ds, pista, avenida));
        helper.callNextWay(0);

        // the helper must stop at the gap and ask, not walk silently past it to the end of the relation
        assertFalse(helper.proposals.isEmpty() && helper.multiWayProposals.isEmpty(),
                "the helper skipped the gap between two ways that only cross");
        assertEquals(pista, helper.currentWay);
    }

    @Test
    void doesNotStopForWaysThatDoJoinOnEndNodes() throws Exception {
        RoutingHelperHarness helper = on(busRoute(ds, way(ds, PISTA_BEFORE), pista));
        helper.callNextWay(0);

        assertTrue(helper.proposals.isEmpty());
        assertTrue(helper.multiWayProposals.isEmpty());
    }

    @Test
    void proposesTurningRightIntoThePartOfTheCrossingWayThatLeavesTheJunctionAsFirstChoice() throws Exception {
        RoutingHelperHarness helper = on(busRoute(ds, pista, avenida));
        helper.callNextWay(0);

        assertTrue(helper.proposals.size() >= 1, "no proposals were made");
        Way first = helper.proposals.get(0).get(0);
        assertEquals(junction, first.firstNode(), "the first proposal must start at the junction");
        assertEquals(avenida.lastNode(), first.lastNode(), "the first proposal must run to the end of 25a Avenida");
        assertEquals("25a Avenida S.O.", first.get("name"));
    }

    @Test
    void doesNotProposeThePartOfTheCrossingWayThatWouldBeDrivenAgainstItsOnewayDirection() throws Exception {
        RoutingHelperHarness helper = on(busRoute(ds, pista, avenida));
        helper.callNextWay(0);

        for (List<Way> proposal : helper.proposals) {
            Way w = proposal.get(0);
            assertFalse(w.lastNode().equals(junction) && w.getNodesCount() > 1 && w.get("oneway") != null
                    && w.getUniqueId() != PISTA_EAST, "proposed a oneway piece that ends at the junction: " + w);
        }
    }

    @Test
    void stillOffersContinuingStraightOnAlongThePista() throws Exception {
        RoutingHelperHarness helper = on(busRoute(ds, pista, avenida));
        helper.callNextWay(0);

        List<Long> offered = helper.proposals.stream().map(p -> p.get(0).getUniqueId()).toList();
        assertTrue(offered.contains(PISTA_EAST), "straight on is no longer offered: " + offered);
    }

    @Test
    void choosingTheTurnSplitsBothWaysAndKeepsTheCorrectPartsInOrder() throws Exception {
        Relation route = busRoute(ds, pista, avenida, way(ds, AVENIDA_AFTER));
        RoutingHelperHarness helper = on(route);
        helper.currentIndex = 0;
        helper.callNextWay(0);
        helper.getNextWayAfterSelection(helper.proposals.get(0));

        List<Way> members = helper.members.stream().map(m -> m.getWay()).toList();
        assertEquals(3, members.size(), "unexpected members: " + ids(members));
        Way travelled = members.get(0);
        Way turn = members.get(1);

        // the Pista was split: the part that is kept ends at the junction instead of running on to the east
        assertEquals(node(ds, 13128981312L), travelled.firstNode());
        assertEquals(junction, travelled.lastNode());
        assertFalse(travelled.getNodes().contains(node(ds, 288512373L)));
        // 25a Avenida was split: the part that is kept starts at the junction and runs on to the next way
        assertEquals(junction, turn.firstNode());
        assertEquals(avenida.lastNode(), turn.lastNode());
        assertEquals(way(ds, AVENIDA_AFTER), members.get(2));
        // every way continues into the next one on end nodes
        for (int i = 0; i + 1 < members.size(); i++) {
            assertEquals(1, org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils
                    .findNumberOfCommonFirstLastNodes(members.get(i), members.get(i + 1)),
                    "members " + i + " and " + (i + 1) + " do not join: " + ids(members));
        }
        // nothing in the relation lists the same way twice
        assertEquals(members.size(), members.stream().distinct().count());
    }

    @Test
    void optionEightBacktrackOffersTheTurnAtTheJunction() throws Exception {
        RoutingHelperHarness helper = on(busRoute(ds, pista, avenida));
        helper.callNextWay(0);
        helper.backtrackCurrentEdge();

        // backtracking walks back from the end of the white way; the junction is among the nodes where it offers ways
        List<Way> offered = helper.backtrackVariants(pista, junction);
        assertFalse(offered.isEmpty(), "option 8 offers nothing at the junction");
        Way turn = offered.stream().filter(w -> w.firstNode().equals(junction)).findFirst().orElse(null);
        assertNotNull(turn, "option 8 does not offer the way that turns off at the junction");
        assertEquals(avenida.lastNode(), turn.lastNode());
        assertTrue(offered.stream().noneMatch(w -> w.lastNode().equals(junction)),
                "option 8 offers a oneway piece that points into the junction");
    }

    @Test
    void optionEightBacktrackReachesTheJunctionWhenWalkingBackFromTheEndOfThePista() throws Exception {
        RoutingHelperHarness helper = on(busRoute(ds, pista, avenida));
        helper.callNextWay(0);
        helper.backtrackCurrentEdge();

        // pressing 8 repeatedly must eventually show the way that turns off at the junction
        assertTrue(helper.backtrackProposals.containsKey(junction)
                || helper.backtrackProposals.values().stream().flatMap(List::stream)
                        .anyMatch(w -> w.firstNode().equals(junction) && w.lastNode().equals(avenida.lastNode())),
                "option 8 never offered the turn: " + helper.backtrackProposals);
    }

    @Test
    void choosingTheTurnFromOptionEightSplitsBothWaysToo() throws Exception {
        Relation route = busRoute(ds, pista, avenida, way(ds, AVENIDA_AFTER));
        RoutingHelperHarness helper = on(route);
        helper.currentIndex = 0;
        helper.callNextWay(0);
        Way turn = helper.backtrackVariants(pista, junction).stream()
                .filter(w -> w.firstNode().equals(junction)).findFirst().orElseThrow();
        helper.currentNode = junction;
        helper.previousCurrentNode = pista.lastNode();
        helper.applyBacktrackChoice(turn);

        List<Way> members = helper.members.stream().map(m -> m.getWay()).toList();
        assertTrue(members.size() >= 3, "unexpected members: " + ids(members));
        assertEquals(junction, members.get(0).lastNode(), "the Pista was not cut at the junction");
        assertEquals(junction, members.get(1).firstNode(), "25a Avenida was not cut at the junction");
        assertEquals(avenida.lastNode(), members.get(1).lastNode());
    }

    /**
     * The relation as it is in the data: 1430789532 (further east along the Pista) sits between the Pista and
     * 25a Avenida, so the helper starts out on the wrong way and the junction is two members back.
     */
    @Test
    void proposesTheTurnFirstEvenWhenAWrongWayIsListedBetweenTheCrossingWays() throws Exception {
        Relation route = busRoute(ds, way(ds, PISTA_BEFORE), pista, way(ds, PISTA_EAST), avenida,
                way(ds, AVENIDA_AFTER));
        RoutingHelperHarness helper = on(route);
        helper.currentIndex = 1;
        helper.callNextWay(1);

        assertFalse(helper.proposals.isEmpty(), "the helper offered nothing");
        Way first = helper.proposals.get(0).get(0);
        assertEquals(junction, first.firstNode(), "the first proposal must be the turn at the junction");
        assertEquals(avenida.lastNode(), first.lastNode());
    }

    @Test
    void choosingTheTurnFoundFurtherBackRemovesTheWrongWayAndSplitsBothWays() throws Exception {
        Relation route = busRoute(ds, way(ds, PISTA_BEFORE), pista, way(ds, PISTA_EAST), avenida,
                way(ds, AVENIDA_AFTER));
        RoutingHelperHarness helper = on(route);
        helper.currentIndex = 1;
        helper.callNextWay(1);
        helper.getNextWayAfterSelection(helper.proposals.get(0));

        List<Way> members = helper.members.stream().map(m -> m.getWay()).toList();
        assertEquals(4, members.size(), "unexpected members: " + ids(members));
        assertEquals(way(ds, PISTA_BEFORE), members.get(0));
        assertEquals(node(ds, 13128981312L), members.get(1).firstNode());
        assertEquals(junction, members.get(1).lastNode(), "the Pista must end at the junction");
        assertEquals(junction, members.get(2).firstNode(), "25a Avenida must start at the junction");
        assertEquals(avenida.lastNode(), members.get(2).lastNode());
        assertEquals(way(ds, AVENIDA_AFTER), members.get(3));
        assertFalse(members.contains(way(ds, PISTA_EAST)), "the wrong way east of the junction is still listed");
        assertEquals(members.size(), members.stream().distinct().count());
    }
}
