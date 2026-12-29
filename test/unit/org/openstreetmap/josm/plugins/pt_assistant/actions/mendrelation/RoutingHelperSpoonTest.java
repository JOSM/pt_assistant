// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/**
 * A spoon: the bus goes in over the handle, around the loop, and out over the handle again. At the bus station of
 * Senec the loop is cut in two at a stop, so both parts of it have the same two end nodes.
 *
 * <pre>
 *                       ,-- LONG  (oneway) --.
 *   road == handle ==  X                     V (stop)
 *                       '-- SHORT (oneway) -'
 * </pre>
 */
@BasicPreferences
@Projection
class RoutingHelperSpoonTest {
    private static final long SHORT = 330133822;
    private static final long LONG = 330133819;
    private static final long NEXT_TO_LOOP = 330133824;
    /** The handle, from the road to the loop. */
    private static final List<Long> HANDLE = List.of(1494939518L, 4539235L, 1494939523L, 381491166L, 381491168L,
        381491170L, 381491172L, 381491171L, 381491173L, 381491169L, NEXT_TO_LOOP);
    private static final long FROM = 1428449066;
    private static final long TO = 426777226;

    private DataSet ds;

    @BeforeEach
    void load() throws Exception {
        ds = RoutingHelperHarness.load(Path.of("test/data/routing-helper-senec-station.osm"));
    }

    private static List<Long> back() {
        List<Long> back = new ArrayList<>(HANDLE);
        Collections.reverse(back);
        return back;
    }

    @SafeVarargs
    private static List<Long> path(List<Long>... parts) {
        return Arrays.stream(parts).flatMap(List::stream).toList();
    }

    private static List<Long> wholeRoute() {
        return path(List.of(FROM), HANDLE, List.of(SHORT, LONG), back(), List.of(TO));
    }

    private RoutingHelperHarness helper(List<Long> ids) throws Exception {
        Relation route = RoutingHelperHarness.busRoute(ds,
            ids.stream().map(id -> RoutingHelperHarness.way(ds, id)).toArray(Way[]::new));
        return RoutingHelperHarness.on(route);
    }

    /** Runs the helper and always takes the first choice, until it is done or has nothing to offer. */
    private static void takeFirstChoices(RoutingHelperHarness h) {
        h.callNextWay(h.currentIndex);
        for (int i = 0; i < 60 && h.ended == 0; i++) {
            List<Way> choice;
            if (!h.multiWayProposals.isEmpty()) {
                choice = h.multiWayProposals.get(0);
            } else if (!h.proposals.isEmpty()) {
                choice = h.proposals.get(0);
            } else {
                return;
            }
            h.multiWayProposals.clear();
            h.proposals.clear();
            h.getNextWayAfterSelection(new ArrayList<>(choice));
        }
    }

    private static void assertNothingToFix(RoutingHelperHarness h) {
        assertTrue(h.proposals.isEmpty() && h.multiWayProposals.isEmpty());
        assertNull(h.removalProposed);
        assertEquals(0, h.journal().total(HelperJournal.Kind.SKIPPED), "gaps left open: " + h.journal().text());
    }

    @Test
    void aRouteThroughTheSpoonIsFine() throws Exception {
        RoutingHelperHarness h = helper(wholeRoute());
        h.callNextWay(0);
        assertEquals(1, h.ended, "the walk stopped at member " + h.currentIndex);
        assertNothingToFix(h);
        assertEquals(wholeRoute(), h.memberIds());
    }

    @Test
    void theWayBackIsFoundFromTheStopInTheLoop() throws Exception {
        RoutingHelperHarness h = helper(path(List.of(FROM), HANDLE, List.of(SHORT), List.of(TO)));
        takeFirstChoices(h);
        assertEquals(wholeRoute(), h.memberIds());
        assertEquals(1, h.ended);
    }

    @Test
    void theWayBackIsFoundAfterTheLoop() throws Exception {
        RoutingHelperHarness h = helper(path(List.of(FROM), HANDLE, List.of(SHORT, LONG), List.of(TO)));
        takeFirstChoices(h);
        assertEquals(wholeRoute(), h.memberIds());
        assertEquals(1, h.ended);
    }

    @Test
    void theHalfThatLeadsBackIsMissing() throws Exception {
        RoutingHelperHarness h = helper(wholeRoute().stream().filter(id -> id != LONG).toList());
        takeFirstChoices(h);
        assertEquals(wholeRoute(), h.memberIds());
        assertEquals(1, h.ended);
    }

    @Test
    void theNextStopAfterTheOneInTheLoopIsOnTheHandle() throws Exception {
        long stopInLoop = 3370434914L;
        long stopOnHandle = 1447802066L;
        for (List<Long> ids : List.of(wholeRoute(), path(List.of(FROM), HANDLE, List.of(SHORT, LONG), List.of(TO)),
                path(List.of(FROM), HANDLE, List.of(SHORT), List.of(TO)))) {
            load();
            // a stop on the way in as well, so that the ways before the loop are between two stops
            Relation route = RoutingHelperHarness.busRoute(ds,
                ids.stream().map(id -> RoutingHelperHarness.way(ds, id)).toArray(Way[]::new));
            int i = 0;
            for (long stop : new long[] {1447802058L, stopInLoop, stopOnHandle}) {
                route.addMember(i++, new RelationMember("stop", RoutingHelperHarness.node(ds, stop)));
            }
            RoutingHelperHarness h = RoutingHelperHarness.on(route);
            h.startMending();
            List<Long> ways = StopLegConnector.routeWays(h.members).stream().map(Way::getUniqueId).toList();
            int shortHalf = ways.indexOf(SHORT);
            assertEquals(List.of(SHORT, LONG, NEXT_TO_LOOP), ways.subList(shortHalf, shortHalf + 3), "from " + ids);
        }
    }

    @Test
    void itWorksWithoutOnewayTagsToo() throws Exception {
        for (long half : new long[] {SHORT, LONG}) {
            RoutingHelperHarness.way(ds, half).remove("oneway");
        }
        for (List<Long> halves : List.of(List.of(SHORT, LONG), List.of(LONG, SHORT))) {
            List<Long> whole = path(List.of(FROM), HANDLE, halves, back(), List.of(TO));
            RoutingHelperHarness h = helper(whole);
            h.callNextWay(0);
            assertEquals(1, h.ended);
            assertNothingToFix(h);

            h = helper(path(List.of(FROM), HANDLE, halves.subList(0, 1), List.of(TO)));
            takeFirstChoices(h);
            assertEquals(whole, h.memberIds());

            List<Long> fromTheStop = path(halves.subList(1, 2), back(), List.of(TO));
            h = helper(fromTheStop);
            h.callNextWay(0);
            assertNothingToFix(h);
        }
    }

    @Test
    void aRouteThatStartsAtTheStopInTheLoopIsFine() throws Exception {
        List<Long> ids = path(List.of(LONG), back(), List.of(TO));
        RoutingHelperHarness h = helper(ids);
        h.callNextWay(0);
        assertEquals(1, h.ended);
        assertNothingToFix(h);
        assertEquals(ids, h.memberIds());
    }

    @Test
    void theLoopTheWrongWayRoundIsNotFine() throws Exception {
        RoutingHelperHarness h = helper(path(List.of(FROM), HANDLE, List.of(LONG, SHORT), back(), List.of(TO)));
        h.callNextWay(0);
        assertEquals(0, h.ended);
    }

    @Test
    void aLoopInOnePieceIsFineToo() throws Exception {
        Way loop = RoutingHelperHarness.way(ds, LONG);
        List<org.openstreetmap.josm.data.osm.Node> nodes = new ArrayList<>(
            RoutingHelperHarness.way(ds, SHORT).getNodes());
        nodes.addAll(loop.getNodes().subList(1, loop.getNodesCount()));
        RoutingHelperHarness.way(ds, SHORT).setDeleted(true);
        loop.setNodes(nodes);
        List<Long> whole = path(List.of(FROM), HANDLE, List.of(LONG), back(), List.of(TO));

        RoutingHelperHarness h = helper(whole);
        h.callNextWay(0);
        assertEquals(1, h.ended, "the walk stopped at member " + h.currentIndex);
        assertNothingToFix(h);
        assertEquals(whole, h.memberIds());

        h = helper(path(List.of(FROM), HANDLE, List.of(LONG), List.of(TO)));
        takeFirstChoices(h);
        assertEquals(whole, h.memberIds());
    }

    /** Joins the last way of the handle and both halves of the loop. */
    private void drawAsOneWay() {
        Way handle = RoutingHelperHarness.way(ds, NEXT_TO_LOOP);
        Way half = RoutingHelperHarness.way(ds, SHORT);
        Way otherHalf = RoutingHelperHarness.way(ds, LONG);
        List<org.openstreetmap.josm.data.osm.Node> nodes = new ArrayList<>(handle.getNodes());
        if (!half.isFirstLastNode(nodes.get(nodes.size() - 1))) {
            Collections.reverse(nodes);
        }
        nodes.addAll(half.getNodes().subList(1, half.getNodesCount()));
        nodes.addAll(otherHalf.getNodes().subList(1, otherHalf.getNodesCount()));
        half.setDeleted(true);
        otherHalf.setDeleted(true);
        handle.setNodes(nodes);
    }

    @Test
    void aHandleAndLoopInOnePieceAreSplit() throws Exception {
        List<Long> handle = HANDLE.subList(0, HANDLE.size() - 1);
        List<Long> back = new ArrayList<>(handle);
        Collections.reverse(back);
        for (List<Long> ids : List.of(path(List.of(FROM), HANDLE, List.of(TO)),
                path(List.of(FROM), HANDLE, List.of(NEXT_TO_LOOP), back, List.of(TO)))) {
            load();
            drawAsOneWay();
            RoutingHelperHarness h = helper(ids);
            h.splitsLoops = true;
            takeFirstChoices(h);
            assertEquals(1, h.ended, "from " + ids);
            assertEquals(1, h.loopsOffered);
            assertEquals(0, h.conflicts);
            assertEquals(h.memberIds(), h.editorIds());
            List<Way> ways = h.members.stream().map(RelationMember::getWay).toList();
            assertEquals(2 * HANDLE.size() + 4, ways.size());
            int first = HANDLE.size() + 1;
            assertEquals(ways.get(first - 1), ways.get(first + 2), "back over the last way of the handle");
            assertTrue(PublicTransportMendRelationAction.isTwinOf(ways.get(first), ways.get(first + 1)));
            assertEquals(back, h.memberIds().subList(first + 3, first + 3 + back.size()));
        }
    }

    @Test
    void theOfferToSplitIsMadeOnce() throws Exception {
        drawAsOneWay();
        RoutingHelperHarness h = helper(path(List.of(FROM), HANDLE, List.of(NEXT_TO_LOOP), List.of(TO)));
        h.callNextWay(0);
        h.currentIndex = 0;
        h.currentNode = null;
        h.callNextWay(0);
        assertEquals(1, h.loopsOffered);
        assertEquals(path(List.of(FROM), HANDLE, List.of(NEXT_TO_LOOP), List.of(TO)), h.memberIds());
    }
}
