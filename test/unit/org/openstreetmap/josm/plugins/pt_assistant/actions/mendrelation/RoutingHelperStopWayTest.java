// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
    void theEndsOfAGapOutsideTheDownloadedAreaAreDownloadedAround() {
        DataSet ds = new DataSet();
        Node exit = new Node(new LatLon(50.0, 4.002));
        Node entry = new Node(new LatLon(50.0, 4.004));
        Way main = new Way();
        Way grey = new Way();
        List<Node> nodes = List.of(new Node(new LatLon(50.0, 4.0)), exit, entry, new Node(new LatLon(50.0, 4.006)));
        nodes.forEach(ds::addPrimitive);
        main.setNodes(nodes.subList(0, 2));
        grey.setNodes(nodes.subList(2, 4));
        ds.addPrimitive(main);
        ds.addPrimitive(grey);

        assertTrue(PublicTransportMendRelationAction.undownloadedGapEnds(main, List.of(exit), grey, Set.of()).isEmpty(),
            "loaded by id: no downloaded area to go by");

        // downloaded around the white way only
        ds.addDataSource(new DataSource(new Bounds(49.999, 3.999, 50.001, 4.0025), "test"));
        assertEquals(List.of(entry),
            PublicTransportMendRelationAction.undownloadedGapEnds(main, List.of(exit), grey, Set.of()),
            "the near end of the grey way lies outside");
        assertTrue(PublicTransportMendRelationAction.undownloadedGapEnds(main, List.of(exit), grey, Set.of(entry)).isEmpty(),
            "not twice");

        ds.addDataSource(new DataSource(new Bounds(49.999, 4.0025, 50.001, 4.005), "test"));
        assertTrue(PublicTransportMendRelationAction.undownloadedGapEnds(main, List.of(exit), grey, Set.of()).isEmpty(),
            "both ends are in the downloaded area now; the far end of the grey way does not count");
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
