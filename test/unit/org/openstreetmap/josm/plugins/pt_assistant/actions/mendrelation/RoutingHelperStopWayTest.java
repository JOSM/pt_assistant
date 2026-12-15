// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.DataSource;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.HelperJournal.Verbosity;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.PublicTransportMendRelationAction.StopWayAnswer;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/**
 * A stop gets the road nearest to it. That is a guess when that road is a dead end or a service road (a driveway
 * next to the stop, say, as seen in Brazil), or when another road is about as near: then the helper asks.
 *
 * <pre>
 *                 S                 driveway R-S, a dead end, highway=service
 *                 |  x stop
 *   W ---- P ---- R ---- Q ---- E   main road P-R-Q, with West and East going on from it
 * </pre>
 */
@BasicPreferences
@Projection
class RoutingHelperStopWayTest {
    private final DataSet ds = new DataSet();
    private final Node w = node(50.0, 3.999);
    private final Node p = node(50.0, 4.0);
    private final Node r = node(50.0, 4.001);
    private final Node q = node(50.0, 4.002);
    private final Node e = node(50.0, 4.003);
    private final Node s = node(50.0003, 4.001);
    private final Way main = way("Main", "tertiary", p, r, q);
    private final Way driveway = way("Driveway", "service", r, s);

    RoutingHelperStopWayTest() {
        way("West", "tertiary", w, p);
        way("East", "tertiary", q, e);
        ds.addDataSource(new DataSource(new Bounds(49.9, 3.9, 50.1, 4.1), "test"));
    }

    private Node node(double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(String name, String highway, Node... nodes) {
        Way way = new Way();
        way.setNodes(List.of(nodes));
        way.put("highway", highway);
        way.put("name", name);
        ds.addPrimitive(way);
        return way;
    }

    private RelationMember stop(double lat, double lon) {
        Node stop = node(lat, lon);
        stop.put("highway", "bus_stop");
        stop.put("public_transport", "platform");
        stop.put("name", "Stop");
        return new RelationMember("platform", stop);
    }

    private RoutingHelperHarness helperWith(RelationMember stop, Way... ways) throws Exception {
        Relation route = RoutingHelperHarness.busRoute(ds, ways);
        route.addMember(0, stop);
        return RoutingHelperHarness.on(route);
    }

    /** Two metres from the driveway, some twenty from the main road. */
    private RelationMember stopByTheDriveway() {
        return stop(50.0002, 4.00103);
    }

    @Test
    void aDeadEndNextToTheStopIsAGuess() throws Exception {
        RoutingHelperHarness h = helperWith(stopByTheDriveway());
        List<StopWayFinder.Candidate> near = StopWayFinder.candidates(h.relation, h.members.get(0), 50);

        assertSame(driveway, near.get(0).way());
        assertTrue(StopWayFinder.isDeadEnd(h.relation, driveway));
        assertFalse(StopWayFinder.isDeadEnd(h.relation, main));
        assertEquals(StopWayFinder.Doubt.DEAD_END, StopWayFinder.doubt(h.relation, near));
    }

    @Test
    void theHelperAsksAndTakesTheRoadTheMapperChose() throws Exception {
        RoutingHelperHarness h = helperWith(stopByTheDriveway());
        h.explain = Verbosity.DETAILED;
        h.stopWayAnswers = (stop, roads) -> {
            assertEquals(List.of(driveway, main), roads.stream().map(StopWayFinder.Candidate::way).limit(2).toList());
            return new StopWayAnswer(main, false);
        };

        assertEquals(List.of(main), h.seedWaysAsking());

        assertEquals(1, h.askedStops.size());
        assertTrue(h.journal().text().contains("Stop Stop: you chose Main as its road. The nearest road is a dead end"),
            h.journal().text());
        assertEquals(List.of(main), h.seedWaysAsking(), "the answer holds for the rest of the run");
        assertEquals(1, h.askedStops.size(), "and is not asked for twice");
    }

    @Test
    void aStopCanBeLeftWithoutARoad() throws Exception {
        RoutingHelperHarness h = helperWith(stopByTheDriveway());
        h.stopWayAnswers = (stop, roads) -> new StopWayAnswer(null, false);

        assertTrue(h.seedWaysAsking().isEmpty());
    }

    @Test
    void stopAskingTakesTheNearestRoadFromThenOn() throws Exception {
        RoutingHelperHarness h = helperWith(stopByTheDriveway());
        h.explain = Verbosity.DETAILED;
        RelationMember second = stop(50.00025, 4.00098);
        h.relation.addMember(1, second);
        h.stopWayAnswers = (stop, roads) -> new StopWayAnswer(roads.get(0).way(), true);

        assertEquals(List.of(driveway), h.seedWaysAsking());

        assertEquals(1, h.askedStops.size(), "the second stop is not asked about");
        assertTrue(h.journal().text().contains("took the likeliest road, Driveway, without asking"), h.journal().text());
    }

    @Test
    void theOnlyRoadNearIsTakenWithoutAsking() throws Exception {
        // beyond the far end of the driveway: the main road is out of reach
        RoutingHelperHarness h = helperWith(stop(50.0005, 4.00103));

        assertEquals(List.of(driveway), h.seedWaysAsking());

        assertTrue(h.askedStops.isEmpty(), "one road that suits a bus: nothing to choose");
    }

    @Test
    void theRoadOtherRoutesUseIsTakenWithoutAskingEvenIfAnotherIsNearer() throws Exception {
        RoutingHelperHarness h = helperWith(stopByTheDriveway());
        RoutingHelperHarness.busRoute(ds, main);

        assertEquals(List.of(main), h.seedWaysAsking());

        assertTrue(h.askedStops.isEmpty(), "other buses run over the main road already");
    }

    @Test
    void aRoadForBusesOnlyIsTakenWithoutAsking() throws Exception {
        RoutingHelperHarness h = helperWith(stopByTheDriveway());
        driveway.put("access", "no");
        driveway.put("psv", "yes");

        assertEquals(List.of(driveway), h.seedWaysAsking());

        assertTrue(h.askedStops.isEmpty(), "closed to all but buses: that is where the bus stops");
    }

    @Test
    void theNodesOfAGapOutsideTheDownloadedAreaGetTheirParentWays() {
        DataSet ds = new DataSet();
        List<Node> nodes = new ArrayList<>();
        for (int k = 0; k < 5; k++) {
            Node node = new Node(100 + k, 1);
            node.setCoor(new LatLon(50.0, 4.0 + k * 0.002));
            nodes.add(node);
            ds.addPrimitive(node);
        }
        Node fresh = new Node(new LatLon(50.0, 4.003));
        ds.addPrimitive(fresh);
        Way white = new Way();
        Way grey = new Way();
        white.setNodes(List.of(nodes.get(0), nodes.get(1)));
        grey.setNodes(List.of(nodes.get(2), fresh, nodes.get(3), nodes.get(4)));
        ds.addPrimitive(white);
        ds.addPrimitive(grey);

        assertEquals(nodes, PublicTransportMendRelationAction.undownloadedNodes(white, grey, Set.of()),
            "loaded by id: nothing counts as downloaded; the new node is unknown to the server");

        // downloaded around the white way and the start of the grey one
        ds.addDataSource(new DataSource(new Bounds(49.999, 3.999, 50.001, 4.005), "test"));
        assertEquals(nodes.subList(3, 5), PublicTransportMendRelationAction.undownloadedNodes(white, grey, Set.of()),
            "the grey way lies partly outside");
        assertTrue(PublicTransportMendRelationAction.undownloadedNodes(white, grey, Set.copyOf(nodes)).isEmpty(),
            "not twice");
        assertEquals("[out:xml][timeout:60];node(id:103,104);way(bn);(._;>;);out meta;",
            PublicTransportMendRelationAction.parentWaysQuery(nodes.subList(3, 5)));

        ds.addDataSource(new DataSource(new Bounds(49.999, 4.005, 50.001, 4.009), "test"));
        assertTrue(PublicTransportMendRelationAction.undownloadedNodes(white, grey, Set.of()).isEmpty(),
            "all downloaded now");
    }

    @Test
    void aSecondStopAlongARoadChosenBeforeIsNotAskedAbout() throws Exception {
        RoutingHelperHarness h = helperWith(stopByTheDriveway());
        h.explain = Verbosity.DETAILED;
        // another stop where the driveway is nearest again, a little further along the main road
        h.relation.addMember(1, stop(50.00012, 4.00101));
        h.stopWayAnswers = (stop, roads) -> new StopWayAnswer(main, false);

        assertEquals(List.of(main), h.seedWaysAsking());

        assertEquals(1, h.askedStops.size(), "asked for the first stop only");
        assertTrue(h.journal().text().contains("without asking, the route runs over that road for another stop"),
            h.journal().text());
    }

    @Test
    void aClearChoiceIsNotAskedAbout() throws Exception {
        // some twenty metres from the main road, the driveway more than ten metres further
        RoutingHelperHarness h = helperWith(stop(50.0002, 4.0005));

        assertEquals(List.of(main), h.seedWaysAsking());

        assertTrue(h.askedStops.isEmpty());
    }

    @Test
    void connectingTheStopsUsesTheMappersAnswerToo() throws Exception {
        RoutingHelperHarness h = helperWith(stopByTheDriveway(), way("Far", "tertiary", node(50.01, 4.01), node(50.01, 4.011)));
        RelationMember stop = h.members.get(0);

        List<StopLegConnector.StopDoubt> doubts = StopLegConnector.doubtfulStops(h.relation, h.members, null);

        assertEquals(1, doubts.size());
        assertEquals(StopWayFinder.Doubt.DEAD_END, doubts.get(0).doubt());
        assertEquals(List.of(driveway, main), doubts.get(0).candidates().stream().map(StopWayFinder.Candidate::way).toList());
        assertSame(driveway, StopLegConnector.anchors(h.relation, h.members, null).get(0).way(), "the guess, unasked");
        Map<OsmPrimitive, Way> decided = new HashMap<>();
        decided.put(stop.getMember(), main);
        assertSame(main, StopLegConnector.anchors(h.relation, h.members, null, decided).get(0).way());
        decided.put(stop.getMember(), null);
        assertNull(StopLegConnector.anchors(h.relation, h.members, null, decided).stream()
            .filter(anchor -> anchor.stop() == stop.getMember()).findFirst().orElse(null), "no road: no fixed point");
    }
}
