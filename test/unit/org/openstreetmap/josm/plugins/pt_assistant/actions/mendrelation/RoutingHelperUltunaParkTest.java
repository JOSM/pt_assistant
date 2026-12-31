// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.LastStopTurn;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/**
 * Line 100 to Ultuna Park. The bus comes from the north, and its last stop is on the east side of the road, just before
 * a loop: it drives past the stop, around the loop, and stops on its way back.
 *
 * <pre>
 *   ROAD
 *    |
 *    + stop_position
 *    | stick          x platform
 *    +
 *   / \ LOOP_BACK
 *   \_/ LOOP_OUT
 * </pre>
 */
@BasicPreferences
@Projection
class RoutingHelperUltunaParkTest {
    private static final long ROAD = 1313777062;
    private static final long LOOP_OUT = 9414133;
    private static final long LOOP_BACK = 1598941467;
    private static final long PLATFORM = 6848146543L;
    private static final long POSITION = 1494142297;

    private DataSet ds;
    /** The way from the stop_position to the loop: a new one, so its id is another one each time it is read. */
    private long stick;
    /** The ways of a route that gets to its last stop. */
    private List<Long> whole;

    @BeforeEach
    void load() throws Exception {
        ds = RoutingHelperHarness.load(Path.of("test/data/routing-helper-ultuna-park.osm"));
        stick = RoutingHelperHarness.node(ds, POSITION).getParentWays().stream().filter(Way::isNew).findFirst().orElseThrow()
            .getUniqueId();
        whole = List.of(ROAD, stick, LOOP_OUT, LOOP_BACK, stick);
    }

    private Relation relation(long id) {
        return (Relation) ds.getPrimitiveById(id, OsmPrimitiveType.RELATION);
    }

    private Relation route(List<Long> ways) {
        Relation route = RoutingHelperHarness.busRoute(ds,
            ways.stream().map(id -> RoutingHelperHarness.way(ds, id)).toArray(Way[]::new));
        route.addMember(0, new RelationMember("stop_exit_only", RoutingHelperHarness.node(ds, PLATFORM)));
        return route;
    }

    private static List<Long> missing(Relation route) {
        return LastStopTurn.of(route).map(t -> t.missing().stream().map(Way::getUniqueId).toList()).orElse(null);
    }

    private static List<Long> ways(RoutingHelperHarness h) {
        return StopLegConnector.routeWays(h.members).stream().map(Way::getUniqueId).toList();
    }

    @Test
    void theRouteAsItIsMappedHasToTurn() {
        for (long id : new long[] {2824111, 18225932}) {
            assertEquals(whole.subList(1, 5), missing(relation(id)), "route " + id);
        }
        assertNull(missing(relation(2824113)), "the bus the other way starts on the right side of the road");
    }

    @Test
    void reachingTheShortWayIsNotReachingTheStop() {
        for (int n = 1; n < whole.size(); n++) {
            assertEquals(whole.subList(n, whole.size()), missing(route(whole.subList(0, n))), "with " + n + " ways");
        }
        assertNull(missing(route(whole)));
    }

    @Test
    void goesOnInTheDirectionTheRouteHas() {
        assertEquals(List.of(LOOP_OUT, stick), missing(route(List.of(ROAD, stick, LOOP_BACK))));
    }

    @Test
    void aOnewayLoopTellsTheDirection() {
        RoutingHelperHarness.way(ds, LOOP_OUT).put("oneway", "-1");
        assertEquals(List.of(stick, LOOP_BACK, LOOP_OUT, stick), missing(route(List.of(ROAD))));
        RoutingHelperHarness.way(ds, LOOP_BACK).put("oneway", "yes");
        assertEquals(List.of(), missing(route(List.of(ROAD))), "no way around: the wrong side is all that is known");
    }

    @Test
    void theLoopCanBeOneClosedWay() {
        Way out = RoutingHelperHarness.way(ds, LOOP_OUT);
        Way back = RoutingHelperHarness.way(ds, LOOP_BACK);
        List<Node> nodes = new ArrayList<>(out.getNodes());
        nodes.addAll(back.getNodes().subList(1, back.getNodesCount()));
        out.setNodes(nodes);
        back.setDeleted(true);
        assertEquals(List.of(stick, LOOP_OUT, stick), missing(route(List.of(ROAD))));
        assertEquals(List.of(stick), missing(route(List.of(ROAD, stick, LOOP_OUT))));
        assertNull(missing(route(List.of(ROAD, stick, LOOP_OUT, stick))));
    }

    @Test
    void aStopOnTheSideWhereTheBusArrivesIsFine() {
        RoutingHelperHarness.node(ds, PLATFORM).setCoor(new LatLon(59.8117, 17.65914));
        assertNull(missing(route(List.of(ROAD))));
    }

    @Test
    void theStopPositionCanBeAMemberToo() {
        Relation route = route(List.of(ROAD, stick));
        route.addMember(0, new RelationMember("stop", RoutingHelperHarness.node(ds, POSITION)));
        assertEquals(whole.subList(2, 5), missing(route));
    }

    @Test
    void otherModesDoNotTurn() {
        Relation route = route(List.of(ROAD));
        route.put("route", "tram");
        assertNull(missing(route));
    }

    @Test
    void theHelperOffersToTurnFromWhereverTheRouteEnds() throws Exception {
        for (int n = 1; n < whole.size(); n++) {
            RoutingHelperHarness h = RoutingHelperHarness.on(route(whole.subList(0, n)));
            h.callNextWay(h.currentIndex);
            assertEquals(0, h.ended, "with " + n + " ways");
            List<Way> offered = h.multiWayProposals.get(0);
            assertEquals(whole.subList(n, 5), offered.stream().map(Way::getUniqueId).toList());
            h.getNextWayAfterSelection(new ArrayList<>(offered));
            assertEquals(1, h.ended);
            assertEquals(whole, ways(h));
            assertEquals(LongStream.concat(LongStream.of(PLATFORM), whole.stream().mapToLong(w -> w)).boxed().toList(),
                h.editorIds());
            assertEquals(whole, StopLegConnector.routeWays(h.relation.getMembers()).stream().map(Way::getUniqueId).toList());
        }
    }

    @Test
    void theMapperCanLeaveItAsItIs() throws Exception {
        RoutingHelperHarness h = RoutingHelperHarness.on(route(List.of(ROAD, stick)));
        h.callNextWay(h.currentIndex);
        h.getNextWayAfterSelection(null);
        assertEquals(1, h.ended);
        assertEquals(List.of(ROAD, stick), ways(h));
    }

    /** With a stop before it, the helper also connects the stops, and looks for ways that no stop needs. */
    @Test
    void theWholeRouteIsLeftAlone() throws Exception {
        Relation route = route(whole);
        Node before = new Node(new LatLon(59.8130, 17.6591));
        before.put("highway", "bus_stop");
        ds.addPrimitive(before);
        route.addMember(0, new RelationMember("platform", before));
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.startMending();
        assertEquals(1, h.ended, h.journal().text());
        assertEquals(whole, ways(h));
        assertTrue(h.proposals.isEmpty() && h.multiWayProposals.isEmpty());
        assertNull(h.removalProposed);
    }

    @Test
    void theRoadsToTurnAreDownloadedOnce() throws Exception {
        RoutingHelperHarness.way(ds, LOOP_OUT).setDeleted(true);
        for (List<Long> ways : List.of(List.of(ROAD), List.of(ROAD, stick))) {
            RoutingHelperHarness h = RoutingHelperHarness.on(route(ways));
            h.onFly = true;
            h.callNextWay(h.currentIndex);
            assertEquals(1, h.ended);
            assertEquals(1, h.apiLabels.stream().filter(l -> l.contains("last stop")).count(), "downloads: " + h.apiLabels);
        }
    }
}
