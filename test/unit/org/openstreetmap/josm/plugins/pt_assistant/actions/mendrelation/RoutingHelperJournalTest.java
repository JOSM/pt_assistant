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
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.HelperJournal.Kind;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.HelperJournal.Verbosity;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/**
 * The routing helper tells what it does to the data, and why, as much as the mapper asked for: nothing, one line
 * for each change, or the change with its reason and the decisions behind it.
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
class RoutingHelperJournalTest {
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

    private Way way(String name, Node... nodes) {
        Way w = new Way();
        w.setNodes(List.of(nodes));
        w.put("highway", "residential");
        w.put("name", name);
        ds.addPrimitive(w);
        return w;
    }

    private RoutingHelperHarness sharedNode(Verbosity level) throws Exception {
        Relation route = RoutingHelperHarness.busRoute(ds, way("Previous", a, b), way("White", b, c, d),
            way("Grey", x, c, y), way("Next", y, z));
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.explain = level;
        h.currentNode = b;
        return h;
    }

    private static String text(RoutingHelperHarness h) {
        return h.journal().text();
    }

    @Test
    void briefGivesOneLineAndOneBubbleForTheSplitsItMadeWithoutAsking() throws Exception {
        RoutingHelperHarness h = sharedNode(Verbosity.BRIEF);

        assertTrue(h.joinAtSharedNode(1, 2));

        assertEquals(1, h.journal().entries().size(), text(h));
        assertTrue(text(h).contains("Split the ways where they meet"), text(h));
        assertTrue(text(h).contains("2 ways split"), text(h));
        assertEquals(1, h.bubbles.size(), "one bubble, not one for each way: " + h.bubbles);
        assertEquals(2, h.journal().total(Kind.SPLIT));
    }

    @Test
    void detailedNamesEachWayAndSaysWhy() throws Exception {
        RoutingHelperHarness h = sharedNode(Verbosity.DETAILED);

        assertTrue(h.joinAtSharedNode(1, 2));

        assertTrue(text(h).contains("Split White"), text(h));
        assertTrue(text(h).contains("Split Grey"), text(h));
        assertTrue(text(h).contains("joins it in the middle"), text(h));
        assertTrue(text(h).contains("the route keeps the one it travels"), text(h));
        assertEquals(1, h.bubbles.size(), "still one bubble: " + h.bubbles);
    }

    @Test
    void offKeepsNothingButStillCounts() throws Exception {
        RoutingHelperHarness h = sharedNode(Verbosity.OFF);

        assertTrue(h.joinAtSharedNode(1, 2));

        assertTrue(h.journal().entries().isEmpty(), text(h));
        assertTrue(h.bubbles.isEmpty(), h.bubbles.toString());
        assertEquals(2, h.journal().total(Kind.SPLIT));
    }

    @Test
    void aSplitTellsWhichOtherRelationsItChanged() throws Exception {
        RoutingHelperHarness h = sharedNode(Verbosity.DETAILED);
        Way white = h.members.get(1).getWay();
        Relation other = new Relation();
        other.put("type", "route");
        other.put("route", "bicycle");
        other.setMembers(List.of(new RelationMember("", white)));
        ds.addPrimitive(other);

        assertTrue(h.joinAtSharedNode(1, 2));

        assertEquals(1, h.journal().total(Kind.OTHER_RELATIONS));
        assertTrue(text(h).contains("1 other relation that uses White now holds both parts"), text(h));
        assertEquals(2, other.getMembersCount(), "JOSM did put both parts in the other relation");
    }

    @Test
    void addingAWayThatComesLaterInTheRouteTellsThatTheLaterOneWasRemoved() throws Exception {
        Way previous = way("Previous", a, b);
        Way white = way("White", b, c);
        Way far = way("Far", y, z);
        Relation route = RoutingHelperHarness.busRoute(ds, previous, white, far);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.wayToReachAfterGap = far;

        h.addNewWays(List.of(far), 0);

        assertEquals(List.of(previous, far, white), StopLegConnector.routeWays(h.members));
        assertTrue(text(h).contains("Added to the route: Far"), text(h));
        assertTrue(text(h).contains("Removed the later occurrence of Far"), text(h));
        assertEquals(1, h.journal().total(Kind.REMOVED));
        assertEquals(1, h.bubbles.size(), "a removal the mapper did not ask for raises a bubble: " + h.bubbles);
    }

    @Test
    void theWayBackOverTheSameStreetsStays() throws Exception {
        Way first = way("First", a, b);
        Way white = way("White", b, c);
        Way grey = way("Grey", c, d);
        Way far = way("Far", d, z);
        Relation route = RoutingHelperHarness.busRoute(ds, first, far, far, grey, white, first);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.wayToReachAfterGap = far;

        h.addNewWays(List.of(white, grey), 0);

        assertEquals(List.of(first, white, grey, far, far, grey, white, first), StopLegConnector.routeWays(h.members));
        assertEquals(0, h.journal().total(Kind.REMOVED));
    }

    @Test
    void detailedSaysWhyARoadIsNotOffered() throws Exception {
        Way white = way("White", a, b);
        Way wrongWay = way("Wrong way", c, b);
        wrongWay.put("oneway", "yes");
        Way open = way("Open", b, x);
        Way footway = way("Footway", b, y);
        footway.put("highway", "footway");
        Relation route = RoutingHelperHarness.busRoute(ds, white, way("Next", y, z));
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.explain = Verbosity.DETAILED;
        h.wayToReachAfterGap = h.members.get(1).getWay();

        List<Way> offered = h.removeInvalidWaysFromParentWays(new ArrayList<>(b.getParentWays()), b, white);

        assertEquals(List.of(open), offered);
        assertTrue(text(h).contains("From White, Wrong way is not offered"), text(h));
        assertTrue(text(h).contains("oneway"), text(h));
        assertTrue(text(h).contains("From White, Footway is not offered"), text(h));
        assertTrue(h.bubbles.isEmpty(), "reasoning never raises a bubble: " + h.bubbles);

        int lines = h.journal().entries().size();
        h.removeInvalidWaysFromParentWays(new ArrayList<>(b.getParentWays()), b, white);
        assertEquals(lines, h.journal().entries().size(), "looking at the junction again does not repeat it");
    }

    @Test
    void briefDoesNotMentionRoadsThatAreNotOffered() throws Exception {
        Way white = way("White", a, b);
        way("Wrong way", c, b).put("oneway", "yes");
        Relation route = RoutingHelperHarness.busRoute(ds, white, way("Next", y, z));
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.wayToReachAfterGap = h.members.get(1).getWay();

        h.removeInvalidWaysFromParentWays(new ArrayList<>(b.getParentWays()), b, white);

        assertTrue(h.journal().entries().isEmpty(), text(h));
    }

    @Test
    void aBatchIsOneLineWhenBriefAndEveryStepWhenDetailed() {
        List<String> bubbles = new ArrayList<>();
        Verbosity[] level = {Verbosity.BRIEF};
        HelperJournal journal = new HelperJournal().withVerbosity(() -> level[0]).withBubbles(bubbles::add);

        journal.batch("Brought the members in line with the track");
        journal.changed(Kind.REMOVED, 3, "Removed from the route: a, b, c", () -> "they leave the track");
        journal.changed(Kind.ADDED, 1, "Added to the route: d", () -> "next to a stop");
        journal.endBatch();

        assertEquals(1, journal.entries().size(), journal.text());
        assertEquals("Brought the members in line with the track: 1 way added, 3 ways removed", journal.text());
        assertEquals(1, bubbles.size());

        level[0] = Verbosity.DETAILED;
        journal.batch("Again");
        journal.changed(Kind.REMOVED, 1, "Removed from the route: e", () -> "it leaves the track");
        journal.endBatch();

        assertEquals(3, journal.entries().size(), journal.text());
        assertTrue(journal.text().contains("Removed from the route: e — it leaves the track"), journal.text());
        assertEquals(2, bubbles.size(), "one bubble for a batch, also when detailed");
    }

    @Test
    void theEndGivesTheTotalsOfTheRun() {
        List<String> bubbles = new ArrayList<>();
        HelperJournal journal = new HelperJournal().withVerbosity(() -> Verbosity.BRIEF).withBubbles(bubbles::add);
        journal.changed(Kind.DOWNLOAD, 1, "Downloading", null);
        journal.changed(Kind.ADDED, 4, "Added to the route: a, b, c and 1 more", null);
        journal.changed(Kind.SPLIT, 1, "Split a", null);
        journal.changed(Kind.SPLIT, -1, "Took back the last split", null);
        journal.quietly(() -> journal.changed(Kind.ADDED, 1, "Added to the route: part of a", null));

        journal.finish("it reached the end of the route");
        journal.finish("it was stopped");

        String last = journal.entries().get(journal.entries().size() - 1).text();
        assertEquals("Routing helper stopped: it reached the end of the route. In total: 1 download, 4 ways added", last);
        assertTrue(journal.isFinished());
        assertEquals(last, bubbles.get(bubbles.size() - 1));
        assertFalse(journal.text().contains("it was stopped"), "only the first end counts");
    }

    @Test
    void skippingAGapIsCountedAndNotToldBack() throws Exception {
        Way white = way("White", a, b);
        Relation route = RoutingHelperHarness.busRoute(ds, white, way("Next", y, z));
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.currentWay = white;

        h.getNextWayAfterSelection(null);

        assertFalse(text(h).contains("Left the gap"), "the mapper chose Skip: " + text(h));
        assertEquals(1, h.journal().total(Kind.SKIPPED));
    }
}
