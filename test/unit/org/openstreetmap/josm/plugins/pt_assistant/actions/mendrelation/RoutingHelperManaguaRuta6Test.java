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

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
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
    private static final Path RUTA_6_EXPORT = Path.of("test/data/routing-helper-managua-ruta-6-export.osm");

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
        helper.backtrackAlongCurrentEdge();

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
        helper.backtrackAlongCurrentEdge();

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

    @ParameterizedTest(name = "Pista: {0}, Avenida: {1}, eastbound member: {2}")
    @CsvSource({
        "true,  true,  true",
        "true,  false, false",
        "false, true,  false",
        "false, false, false",
        "true,  false, true",
        "false, true,  true",
        "false, false, true"
    })
    void firstChoiceRepairsTheExportedRouteFromBeforeTheJunction(
            boolean hasPista, boolean hasAvenida, boolean hasEast) throws Exception {
        DataSet data = load(RUTA_6_EXPORT);
        Relation route = exportedRoute(data);
        Way start = way(data, PISTA_BEFORE);
        Way destination = way(data, AVENIDA_AFTER);
        Node turn = node(data, JUNCTION);
        List<Node> pistaNodes = way(data, PISTA).getNodes();
        List<Node> avenidaNodes = way(data, AVENIDA).getNodes();

        route.setMembers(route.getMembers().stream().filter(member -> {
            long id = member.getMember().getUniqueId();
            return (hasPista || id != PISTA) && (hasAvenida || id != AVENIDA)
                    && (hasEast || id != PISTA_EAST);
        }).toList());

        RoutingHelperHarness helper = on(route);
        helper.callNextWay(0);
        List<List<Way>> choices = helper.proposals.isEmpty() ? helper.multiWayProposals : helper.proposals;
        assertFalse(choices.isEmpty(), "expected a repair choice");
        List<Way> firstChoice = choices.get(0);
        helper.proposals.clear();
        helper.multiWayProposals.clear();
        helper.getNextWayAfterSelection(firstChoice);

        assertEquals(helper.members, route.getMembers(), "the relation editor saved a different repair");
        List<Way> repaired = route.getMembers().stream().map(RelationMember::getWay).toList();
        assertEquals(4, repaired.size(), "unexpected members: " + ids(repaired));
        assertEquals(start, repaired.get(0));
        assertEquals(pistaNodes.subList(0, pistaNodes.indexOf(turn) + 1), repaired.get(1).getNodes());
        assertEquals(avenidaNodes.subList(avenidaNodes.indexOf(turn), avenidaNodes.size()), repaired.get(2).getNodes());
        assertEquals(destination, repaired.get(3));
        assertTrue(data.getWays().stream().anyMatch(way ->
                way.getNodes().equals(pistaNodes.subList(pistaNodes.indexOf(turn), pistaNodes.size()))));
        assertTrue(data.getWays().stream().anyMatch(way ->
                way.getNodes().equals(avenidaNodes.subList(0, avenidaNodes.indexOf(turn) + 1))));
        assertTrue(helper.proposals.isEmpty() && helper.multiWayProposals.isEmpty(), "the repaired route still has a gap");
    }

    @Test
    void stillOffersTheStraightContinuationWhenTheFirstChoiceBypassesTheEastboundMember() throws Exception {
        DataSet data = load(RUTA_6_EXPORT);
        Way start = way(data, PISTA_BEFORE);
        Way pistaWay = way(data, PISTA);
        Way east = way(data, PISTA_EAST);
        Way destination = way(data, AVENIDA_AFTER);
        Relation route = busRoute(data, start, east, destination);
        RoutingHelperHarness helper = on(route);
        helper.callNextWay(0);

        assertFalse(helper.multiWayProposals.get(0).equals(List.of(pistaWay)));
        assertTrue(helper.multiWayProposals.contains(List.of(pistaWay)));
        helper.getNextWayAfterSelection(List.of(pistaWay));

        assertEquals(List.of(start, pistaWay, east, destination),
                route.getMembers().stream().map(RelationMember::getWay).toList());
    }

    @Test
    void retainsTheEastboundMemberWhenItConnectsToTheFollowingWay() throws Exception {
        DataSet data = load(RUTA_6_EXPORT);
        Way start = way(data, PISTA_BEFORE);
        Way pistaWay = way(data, PISTA);
        Way east = way(data, PISTA_EAST);
        Way following = way(data, 226270469L);
        Relation route = busRoute(data, start, east, following);
        RoutingHelperHarness helper = on(route);
        helper.callNextWay(0);

        assertEquals(List.of(pistaWay), helper.multiWayProposals.get(0));
        helper.getNextWayAfterSelection(helper.multiWayProposals.get(0));

        assertEquals(List.of(start, pistaWay, east, following),
                route.getMembers().stream().map(RelationMember::getWay).toList());
    }

    @ParameterizedTest(name = "bus-specific oneway: {0}")
    @CsvSource({"false", "true"})
    void doesNotSuggestTheBridgeAgainstTheAvenidaOneway(boolean busSpecific) throws Exception {
        DataSet data = load(RUTA_6_EXPORT);
        Way start = way(data, PISTA_BEFORE);
        Way destination = way(data, AVENIDA_AFTER);
        Way avenidaWay = way(data, AVENIDA);
        if (busSpecific) {
            List<Node> reversed = new ArrayList<>(avenidaWay.getNodes());
            Collections.reverse(reversed);
            avenidaWay.setNodes(reversed);
            avenidaWay.remove("oneway");
            avenidaWay.put("oneway:bus", "yes");
        } else {
            avenidaWay.put("oneway", "-1");
        }
        RoutingHelperHarness helper = on(busRoute(data, start, destination));
        helper.callNextWay(0);

        assertFalse(Stream.concat(helper.proposals.stream(), helper.multiWayProposals.stream())
                .flatMap(List::stream).anyMatch(way -> avenidaWay.get("name").equals(way.get("name"))));
    }

    @Test
    void decliningTheSecondSplitLeavesTheWaysAndRelationIntact() throws Exception {
        DataSet data = load(RUTA_6_EXPORT);
        Way start = way(data, PISTA_BEFORE);
        Way destination = way(data, AVENIDA_AFTER);
        Way pistaWay = way(data, PISTA);
        Way avenidaWay = way(data, AVENIDA);
        List<Node> pistaNodes = pistaWay.getNodes();
        List<Node> avenidaNodes = avenidaWay.getNodes();
        Relation route = busRoute(data, start, destination);
        List<RelationMember> originalMembers = route.getMembers();
        List<RelationMember> originalExportMembers = exportedRoute(data).getMembers();

        RoutingHelperHarness helper = on(route);
        helper.callNextWay(0);
        List<Way> bridge = helper.multiWayProposals.get(0);
        assertEquals(2, bridge.size());
        helper.declineSplitOf(bridge.get(1));
        helper.getNextWayAfterSelection(bridge);

        assertEquals(originalMembers, helper.members);
        assertEquals(originalMembers, route.getMembers());
        assertEquals(originalExportMembers, exportedRoute(data).getMembers());
        assertEquals(pistaNodes, pistaWay.getNodes());
        assertEquals(avenidaNodes, avenidaWay.getNodes());
    }

    private static Relation exportedRoute(DataSet data) {
        return (Relation) data.getPrimitiveById(2607580L, OsmPrimitiveType.RELATION);
    }
}
