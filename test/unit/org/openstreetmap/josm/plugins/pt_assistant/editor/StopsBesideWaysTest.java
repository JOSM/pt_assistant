// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionType;
import org.openstreetmap.josm.plugins.pt_assistant.editor.StopsBesideWays.Problem;
import org.openstreetmap.josm.plugins.pt_assistant.editor.StopsBesideWays.Reason;
import org.openstreetmap.josm.plugins.pt_assistant.editor.StopsBesideWays.Row;
import org.openstreetmap.josm.spi.preferences.Config;

/** Tests {@link StopsBesideWays}. The road has four ways of about 280 m, from west to east. */
class StopsBesideWaysTest {

    private final DataSet ds = new DataSet();
    private final List<Way> ways = new ArrayList<>();
    private Relation route;
    private Node a;
    private Node b;
    private Node c;

    @BeforeAll
    static void initConfig() {
        Preferences prefs = new Preferences();
        prefs.enableSaveOnPut(false);
        Config.setPreferencesInstance(prefs);
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    @BeforeEach
    void road() {
        Node previous = node(4, 51);
        for (int i = 1; i <= 4; i++) {
            Node middle = node(4 + i * 0.004 - 0.002, 51);
            Node next = node(4 + i * 0.004, 51);
            Way way = new Way();
            way.setNodes(List.of(previous, middle, next));
            way.put("highway", "primary");
            ds.addPrimitive(way);
            ways.add(way);
            previous = next;
        }
        a = platform(4.002, "A");
        b = platform(4.0085, "B");
        c = platform(4.011, "C");
        route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        ds.addPrimitive(route);
    }

    private Node node(double lon, double lat) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Node platform(double lon, String name) {
        Node n = node(lon, 50.99993);
        n.put("highway", "bus_stop");
        n.put("public_transport", "platform");
        n.put("name", name);
        return n;
    }

    private StopsBesideWays arrange(OsmPrimitive... members) {
        List<RelationMember> list = new ArrayList<>();
        for (OsmPrimitive p : members) {
            list.add(new RelationMember(p instanceof Way ? "" : "platform", p));
        }
        return new StopsBesideWays(route, list);
    }

    private static Row row(int way, boolean first, int stop, Problem problem) {
        return new Row(way, first, stop, problem);
    }

    @Test
    void stopsAreNextToTheirWay() {
        StopsBesideWays layout = arrange(a, b, c, ways.get(0), ways.get(1), ways.get(2), ways.get(3));
        assertEquals(List.of(row(3, true, 0, Problem.NONE), row(4, true, -1, Problem.NONE), row(5, true, 1, Problem.NONE),
            row(5, false, 2, Problem.NONE), row(6, true, -1, Problem.NONE)), layout.rows());
        assertEquals(2, layout.number(1));
        // the relation in the data is only looked at
        assertEquals(0, route.getMembersCount());
        assertTrue(a.getReferrers().isEmpty());
    }

    @Test
    void aStopPositionAndItsPlatformShareTheirNumberAndPlace() {
        Node position = ways.get(0).getNode(1);
        position.put("public_transport", "stop_position");
        position.put("name", "A");
        StopsBesideWays layout = arrange(position, a, b, ways.get(0), ways.get(1), ways.get(2));
        assertEquals(List.of(row(3, true, 0, Problem.NONE), row(3, false, 1, Problem.NONE)), layout.rows().subList(0, 2));
        assertEquals(1, layout.number(0));
        assertEquals(1, layout.number(1));
        assertEquals(2, layout.number(2));
    }

    @Test
    void aStopThatIsListedTooLateIsAtItsWayAndMarked() {
        StopsBesideWays layout = arrange(b, c, a, ways.get(0), ways.get(1), ways.get(2), ways.get(3));
        assertEquals(row(3, true, 2, Problem.OUT_OF_ORDER), layout.rows().get(0));
        assertEquals(Problem.NONE, layout.rows().get(2).problem());
    }

    @Test
    void aStopWithoutAWayComesAfterThePreviousOne() {
        Node far = node(4.004, 51.05);
        far.put("highway", "bus_stop");
        far.put("public_transport", "platform");
        StopsBesideWays layout = arrange(a, far, b, ways.get(0), ways.get(1), ways.get(2));
        assertEquals(List.of(row(3, true, 0, Problem.NONE), row(-1, false, 1, Problem.NO_WAY)), layout.rows().subList(0, 2));
        // and without any way all stops are still there
        assertEquals(3, arrange(a, far, b).rows().size());
        assertEquals(0, arrange().rows().size());
    }

    @Test
    void whatIsNotDownloadedIsNoMistake() {
        Node unknown = new Node(123);
        ds.addPrimitive(unknown);
        StopsBesideWays layout = arrange(a, unknown, ways.get(0));
        assertEquals(row(-1, false, 1, Problem.NOT_LOADED), layout.rows().get(1));
    }

    @Test
    void everyMemberIsShownOnce() {
        StopsBesideWays layout = arrange(ways.get(3), c, ways.get(0), a, ways.get(2), ways.get(0), route);
        assertEquals(List.of(0, 2, 4, 5, 6), layout.rows().stream().filter(Row::first).map(Row::way).toList());
        assertEquals(List.of(1, 3), layout.rows().stream().map(Row::stop).filter(s -> s >= 0).sorted().toList());
    }

    @Test
    void rowsHaveTheLegTheyArePartOf() {
        // a at the first way, b and c at the third one: nothing before a, and nothing after c
        StopsBesideWays layout = arrange(b, c, ways.get(0), ways.get(1), ways.get(2), ways.get(3));
        assertEquals(List.of(-1, -1, 0, 0, -1), legs(layout));
        layout = arrange(a, b, c, ways.get(0), ways.get(1), ways.get(2), ways.get(3));
        // c is where the last leg ends
        assertEquals(List.of(0, 0, 1, 1, -1), legs(layout));
        assertEquals(List.of(-1), legs(arrange(ways.get(0))));
    }

    private static List<Integer> legs(StopsBesideWays layout) {
        List<Integer> legs = new ArrayList<>();
        for (int r = 0; r < layout.rows().size(); r++) {
            legs.add(layout.leg(r));
        }
        return legs;
    }

    @Test
    void waysAndStopsAreReversedOnTheirOwn() {
        StopsBesideWays layout = arrange(a, b, c, ways.get(0), ways.get(1), ways.get(2));
        assertEquals(List.of(List.of(3, 5), List.of(0, 1)), layout.toReverse(Set.of(0, 1, 3, 5)));
        assertEquals(List.of(List.of(3, 4)), layout.toReverse(Set.of(2, 3, 4)));
        assertEquals(List.of(), layout.toReverse(Set.of(2, 3)));
        assertEquals(List.of(List.of(3, 4, 5), List.of(0, 1, 2)), layout.toReverse(Set.of(2)));
    }

    @Test
    void gapsAreBetweenTheWaysOnly() {
        // the stops between the ways are no gaps
        StopsBesideWays layout = arrange(ways.get(0), a, ways.get(1), b, ways.get(2), ways.get(3));
        assertEquals(List.of(), layout.gaps());
        assertTrue(layout.allWaysKnown());
        assertTrue(layout.connection(2).linkPrev && layout.connection(2).linkNext);
        assertEquals(-1, layout.nextGap(Set.of(), true));

        // without the second way there is one
        layout = arrange(a, ways.get(0), ways.get(2), ways.get(3));
        assertEquals(List.of(1), layout.gaps());
        // and nothing is known about a way that is not downloaded
        layout = arrange(ways.get(0), new Way(99), ways.get(2));
        assertEquals(List.of(), layout.gaps());
        assertFalse(layout.allWaysKnown());
        assertFalse(arrange(a, b).allWaysKnown());
    }

    @Test
    void theRouteIsReadyWhenEachStopIsAtItsWayToo() {
        assertTrue(arrange(a, b, c, ways.get(0), ways.get(1), ways.get(2)).isComplete());
        // the ways are connected, but one stop is not at any of them
        StopsBesideWays layout = arrange(a, b, c, ways.get(0), ways.get(1));
        assertEquals(List.of(), layout.gaps());
        assertTrue(layout.allWaysKnown());
        assertFalse(layout.isComplete());
        // a gap, stops in the wrong order, no stops, no ways, a way that is not downloaded
        assertFalse(arrange(a, b, c, ways.get(0), ways.get(2)).isComplete());
        assertFalse(arrange(b, a, c, ways.get(0), ways.get(1), ways.get(2)).isComplete());
        assertFalse(arrange(ways.get(0), ways.get(1)).isComplete());
        assertFalse(arrange(a, b).isComplete());
        assertFalse(arrange(a, ways.get(0), new Way(99)).isComplete());
    }

    /** Asked for in the recording of 2026-12-26: ways that go on beyond the last platform. */
    @Test
    void theWaysBeyondTheFirstAndTheLastStopAreKnown() {
        Node b2 = platform(4.0075, "B2"); // at the second way
        StopsBesideWays layout = arrange(b2, c, ways.get(0), ways.get(1), ways.get(2), ways.get(3));
        assertEquals(List.of(-1, 0, 0, 1), IntStream.range(2, 6).map(layout::beyondStops).boxed().toList());
        assertFalse(layout.isComplete(), "there are ways that the route does not need");
        // each way is between the stops, or at one of them
        layout = arrange(a, c, ways.get(0), ways.get(1), ways.get(2));
        assertEquals(List.of(0, 0, 0), IntStream.range(2, 5).map(layout::beyondStops).boxed().toList());
        assertEquals(0, layout.beyondStops(0), "a stop");
        // the bus turns after the last stop and passes it again
        layout = arrange(a, c, ways.get(0), ways.get(1), ways.get(2), ways.get(3), ways.get(2), ways.get(1));
        assertEquals(List.of(0, 0, 0, 0, 0, 1), IntStream.range(2, 8).map(layout::beyondStops).boxed().toList());
    }

    @Test
    void nothingIsBeyondAStopWhoseWayIsNotKnown() {
        // the last stop has no way yet: the ways after the stop before it lead there
        StopsBesideWays layout = arrange(a, b, platform(4.03, "D"), ways.get(0), ways.get(1), ways.get(2), ways.get(3));
        assertEquals(0, IntStream.range(3, 7).filter(i -> layout.beyondStops(i) != 0).count());
        // the stops are listed the other way round
        StopsBesideWays reversed = arrange(c, a, ways.get(0), ways.get(1), ways.get(2), ways.get(3));
        assertEquals(0, IntStream.range(2, 6).filter(i -> reversed.beyondStops(i) != 0).count());
        StopsBesideWays noStops = arrange(ways.get(0), ways.get(1));
        assertEquals(0, noStops.beyondStops(0));
    }

    @Test
    void theRemoveButtonIsTheFirstOneAtTheBottom() {
        assertEquals(EditorButton.REMOVE, Stream.of(EditorButton.values())
            .filter(button -> button.bar() == EditorButton.Bar.WAYS_BOTTOM).findFirst().orElseThrow());
    }

    @Test
    void membersThatWereAddedSinceAreLeftOut() {
        StopsBesideWays layout = arrange(a, ways.get(0), ways.get(2));
        assertEquals(Set.of(0, 2), layout.known(Set.of(0, 2, 3, 197)));
        assertEquals(Set.of(), layout.known(Set.of(197)));
    }

    @Test
    void oneGoesFromGapToGap() {
        // gaps after 1 and 2; a is on way 1
        StopsBesideWays layout = arrange(a, ways.get(0), ways.get(2), ways.get(0), ways.get(1));
        assertEquals(List.of(1, 2), layout.gaps());
        assertEquals(1, layout.nextGap(Set.of(), true));
        assertEquals(2, layout.nextGap(Set.of(), false));
        assertEquals(1, layout.nextGap(Set.of(0), true));
        assertEquals(2, layout.nextGap(Set.of(1), true));
        assertEquals(-1, layout.nextGap(Set.of(2), true));
        assertEquals(2, layout.nextGap(Set.of(3, 4), false));
        assertEquals(1, layout.nextGap(Set.of(2), false));
        assertEquals(-1, layout.nextGap(Set.of(1), false));
    }

    private static WayConnectionType connection(boolean previous, boolean next) {
        return new WayConnectionType(previous, next, WayConnectionType.Direction.FORWARD);
    }

    private static String line(StopsBesideWays layout, int row, WayConnectionType whole) {
        WayConnectionType part = layout.partOfLine(row, whole);
        return part == null ? "" : part.linkPrev + " " + part.linkNext + " " + part.direction;
    }

    @Test
    void theLineGoesOnOverAllRowsOfAWay() {
        // way 4 has two stops, then there is a stop without a way, way 5 has none, and way 6 has c
        Node second = platform(4.003, "A2");
        Node far = node(4.004, 51.05);
        far.put("highway", "bus_stop");
        StopsBesideWays layout = arrange(a, second, far, c, ways.get(0), ways.get(1), ways.get(2));
        assertEquals(List.of(4, 4, -1, 5, 6), layout.rows().stream().map(Row::way).toList());
        assertEquals(4, layout.wayOfLine(2));
        assertEquals("true true FORWARD", line(layout, 0, connection(true, true)));
        assertEquals("true true NONE", line(layout, 1, connection(true, true)));
        assertEquals("true true NONE", line(layout, 2, connection(true, true)));
        // gaps are only at the ends of the way
        assertEquals("false true FORWARD", line(layout, 0, connection(false, false)));
        assertEquals("true false NONE", line(layout, 1, connection(false, false)));
        assertEquals("", line(layout, 2, connection(false, false)));
        // one row: as in the first tab
        WayConnectionType single = connection(true, false);
        assertTrue(single == layout.partOfLine(3, single));
        assertEquals("", line(arrange(far, ways.get(0)), 0, new WayConnectionType()));

        // the directions part in the first row and meet again in the last one
        WayConnectionType split = connection(true, true);
        split.isOnewayLoopForwardPart = true;
        split.isOnewayHead = true;
        split.isOnewayTail = true;
        assertTrue(layout.partOfLine(0, split).isOnewayHead && !layout.partOfLine(0, split).isOnewayTail);
        assertTrue(!layout.partOfLine(1, split).isOnewayHead && layout.partOfLine(1, split).isOnewayTail);
        assertFalse(layout.partOfLine(2, split).isOnewayLoopForwardPart);
    }

    @Test
    void newMembersGoToTheirOwnColumn() {
        // rows: way 3 with a, way 4, way 5 with b and c, way 6
        StopsBesideWays layout = arrange(a, b, c, ways.get(0), ways.get(1), ways.get(2), ways.get(3));
        // next to members of the same column
        assertEquals(2, layout.insertAt(true, false, Set.of(1)));
        assertEquals(1, layout.insertAt(true, true, Set.of(1)));
        assertEquals(5, layout.insertAt(false, false, Set.of(1, 4)));
        // a stop at a way: after the stops up to that way, before the ones from there
        assertEquals(1, layout.insertAt(true, false, Set.of(4)));
        assertEquals(1, layout.insertAt(true, true, Set.of(4)));
        assertEquals(3, layout.insertAt(true, true, Set.of(6)));
        // a way at a stop
        assertEquals(6, layout.insertAt(false, false, Set.of(1)));
        assertEquals(5, layout.insertAt(false, true, Set.of(1)));
        // at the start and at the end
        assertEquals(0, layout.insertAt(true, true, Set.of()));
        assertEquals(3, layout.insertAt(true, false, Set.of()));
        assertEquals(3, layout.insertAt(false, true, Set.of()));
        assertEquals(7, layout.insertAt(false, false, Set.of()));
        assertEquals(0, arrange(ways.get(0)).insertAt(true, false, Set.of()));
        assertEquals(1, arrange(a).insertAt(false, true, Set.of()));
    }

    @Test
    void membersOnlyMoveWithinTheirColumn() {
        StopsBesideWays layout = arrange(a, b, ways.get(0), ways.get(1));
        assertTrue(layout.canMove(Set.of(0), 1));
        assertFalse(layout.canMove(Set.of(1), 1));
        assertFalse(layout.canMove(Set.of(0, 1), 1));
        assertFalse(layout.canMove(Set.of(2), -1));
        assertTrue(layout.canMove(Set.of(3), -1));
        assertFalse(layout.canMove(Set.of(3), 1));
        assertFalse(layout.canMove(Set.of(), 1));
    }

    /** Rows: way 3 with A, way 4, way 5 with B, way 5 with C, way 6. */
    @Test
    void theStopThatWasServedLastBelongsToAWay() {
        StopsBesideWays layout = arrange(a, b, c, ways.get(0), ways.get(1), ways.get(2), ways.get(3));
        assertEquals(List.of(2, 0, 0), layout.around(3));
        assertEquals(List.of(2, 0, 1), layout.around(4), "the next stop, the last stop, the way");
        assertEquals(List.of(3, 3), layout.around(5), "the last of the stops at the way");
        assertEquals(List.of(3, 4), layout.around(6), "no stop after it");
        assertEquals(List.of(3, 2, 2), layout.around(1), "a stop itself");
        assertEquals(List.of(), layout.around(99));
        assertEquals(List.of(), layout.around(-1));
    }

    @Test
    void theFirstAndTheLastStopAreFoundWithTheirStopPosition() {
        Node position = ways.get(0).getNode(1);
        position.put("public_transport", "stop_position");
        position.put("name", "A");
        StopsBesideWays layout = arrange(position, a, b, c, ways.get(0), ways.get(1), ways.get(2));
        assertEquals(List.of(0, 1), layout.endStop(false));
        assertEquals(List.of(3), layout.endStop(true));
        assertEquals(List.of(), arrange(ways.get(0)).endStop(true));
    }

    @Test
    void tooManyAndTooFewWaysAtTheEndsAreFound() {
        // a at the first way, b and c at the third one
        StopsBesideWays right = arrange(a, b, c, ways.get(0), ways.get(1), ways.get(2));
        assertFalse(right.isEndWrong(false));
        assertFalse(right.isEndWrong(true));
        StopsBesideWays tooMany = arrange(a, b, c, ways.get(0), ways.get(1), ways.get(2), ways.get(3));
        assertFalse(tooMany.isEndWrong(false));
        assertTrue(tooMany.isEndWrong(true));
        StopsBesideWays tooFew = arrange(a, b, c, ways.get(0), ways.get(1));
        assertFalse(tooFew.isEndWrong(false));
        assertTrue(tooFew.isEndWrong(true));
        StopsBesideWays manyAtTheStart = arrange(b, c, ways.get(1), ways.get(2));
        assertTrue(manyAtTheStart.isEndWrong(false));
        assertFalse(manyAtTheStart.isEndWrong(true));
        assertTrue(arrange(a, b, c, ways.get(1), ways.get(2)).isEndWrong(false), "too few at the start");
        assertFalse(arrange(ways.get(0)).isEndWrong(true), "no stops");
        assertTrue(right.allMembersKnown());
        Node unknown = new Node(123);
        ds.addPrimitive(unknown);
        assertFalse(arrange(a, unknown, ways.get(0)).allMembersKnown());
    }

    @Test
    void aLastStopWithoutAWayIsBelowTheWays() {
        // the ways end before c
        StopsBesideWays layout = arrange(a, c, ways.get(0), ways.get(1));
        assertEquals(List.of(row(2, true, 0, Problem.NONE), row(3, true, -1, Problem.NONE),
            row(-1, false, 1, Problem.NO_WAY)), layout.rows());
        assertEquals(4, layout.insertAt(false, true, Set.of(1)), "a way for it comes after the others");
        // and a first stop is above them
        layout = arrange(a, c, ways.get(1), ways.get(2));
        assertEquals(row(-1, false, 0, Problem.NO_WAY), layout.rows().get(0));
        assertEquals(2, layout.insertAt(false, false, Set.of(0)));
    }

    private static Map<Reason, List<Integer>> reasons(StopsBesideWays layout) {
        assertEquals(layout.reasons().isEmpty(), layout.isComplete());
        return layout.reasons();
    }

    @Test
    void theReasonsWhyTheRouteIsNotReadyAreKnown() {
        assertEquals(Map.of(), reasons(arrange(a, b, c, ways.get(0), ways.get(1), ways.get(2))));
        assertEquals(Map.of(Reason.GAP, List.of(2), Reason.STOP_WITHOUT_WAY, List.of(1)),
            reasons(arrange(a, platform(4.03, "D"), ways.get(0), ways.get(2))));
        assertEquals(Set.of(Reason.STOP_ORDER), reasons(arrange(b, a, c, ways.get(0), ways.get(1), ways.get(2))).keySet());
        assertEquals(Map.of(Reason.NO_STOPS, List.of()), reasons(arrange(ways.get(0), ways.get(1))));
        assertTrue(reasons(arrange(a, b)).containsKey(Reason.NO_WAYS));
        assertTrue(reasons(arrange(a, ways.get(0), new Way(99))).containsKey(Reason.NOT_DOWNLOADED));
        assertEquals(Map.of(Reason.BEFORE_FIRST_STOP, List.of(2), Reason.AFTER_LAST_STOP, List.of(5)),
            reasons(arrange(platform(4.0075, "B2"), c, ways.get(0), ways.get(1), ways.get(2), ways.get(3))));
    }

    @Test
    void aWayThatIsNotSplitAtTheLastStopIsAReason() {
        Node middle = ways.get(2).getNode(1);
        middle.put("public_transport", "stop_position");
        StopsBesideWays layout = new StopsBesideWays(route, List.of(new RelationMember("platform", a), new RelationMember("stop", middle),
            new RelationMember("", ways.get(0)), new RelationMember("", ways.get(1)), new RelationMember("", ways.get(2))));
        assertEquals(Map.of(Reason.SPLIT_AT_LAST_STOP, List.of(4)), reasons(layout));
        Node end = ways.get(2).lastNode();
        end.put("public_transport", "stop_position");
        layout = new StopsBesideWays(route, List.of(new RelationMember("platform", a), new RelationMember("stop", end),
            new RelationMember("", ways.get(0)), new RelationMember("", ways.get(1)), new RelationMember("", ways.get(2))));
        assertEquals(Map.of(), reasons(layout));
    }

    @Test
    void onewaysAndTurnRestrictionsAreReasons() {
        ways.get(1).put("oneway", "-1");
        assertEquals(Map.of(Reason.AGAINST_ONEWAY, List.of(4)),
            reasons(arrange(a, b, c, ways.get(0), ways.get(1), ways.get(2))));
        ways.get(1).put("oneway:bus", "no");
        assertEquals(Map.of(), reasons(arrange(a, b, c, ways.get(0), ways.get(1), ways.get(2))));

        Relation restriction = new Relation();
        restriction.put("type", "restriction");
        restriction.put("restriction", "no_straight_on");
        restriction.setMembers(List.of(new RelationMember("from", ways.get(1)), new RelationMember("via", ways.get(1).lastNode()),
            new RelationMember("to", ways.get(2))));
        ds.addPrimitive(restriction);
        assertEquals(Map.of(Reason.FORBIDDEN_TURN, List.of(4)),
            reasons(arrange(a, b, c, ways.get(0), ways.get(1), ways.get(2))));
        restriction.put("except", "bus");
        assertEquals(Map.of(), reasons(arrange(a, b, c, ways.get(0), ways.get(1), ways.get(2))));
    }
}
