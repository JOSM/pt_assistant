// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeout;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionTypeCalculator;
import org.openstreetmap.josm.plugins.pt_assistant.TestEditors;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxGuide;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/**
 * The bicycle helper walks the ways of the route only, while the relation editor lists its guideposts as well: what
 * the helper changes has to end up at the right row.
 *
 * <pre>
 *   post   A --first-- B --second-- C --third-- D --fourth-- E
 *                      |
 *                     side
 * </pre>
 */
@BasicPreferences
@Projection
class BicycleHelperTest {
    /** The bicycle helper without a relation editor; the walk stops after each choice. */
    private static class Helper extends PersonalTransportMendRelationAction {
        Helper() {
            super(null);
        }

        @Override
        public void callNextWay(int idx) {
            // only the choice before it is tested
        }

        @Override
        void deleteExtraWays() {
            // the end of the walk
        }

        @Override
        public void save() {
            memberTableModel.applyToRelation(relation);
        }
    }

    private final DataSet ds = new DataSet();
    private final Node a = node(1, 4.0);
    private final Node b = node(2, 4.001);
    private final Node c = node(3, 4.002);
    private final Node d = node(4, 4.003);
    private final Node e = node(5, 4.004);
    private final Node post = node(6, 4.005);
    private final Node away = node(7, 4.006);
    private final Way first = way(1, a, b);
    private final Way second = way(2, b, c);
    private final Way third = way(3, c, d);
    private final Way fourth = way(4, d, e);
    private final Way side = way(5, b, away);
    private Helper h;

    private Node node(long id, double lon) {
        Node n = new Node(id, 1);
        n.setCoor(new LatLon(50, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(long id, Node... nodes) {
        Way w = new Way(id, 1);
        w.setNodes(List.of(nodes));
        w.put("highway", "residential");
        ds.addPrimitive(w);
        return w;
    }

    @BeforeEach
    void setUp() {
        UndoRedoHandler.getInstance().clean();
    }

    private void helperOn(OsmPrimitive... members) throws Exception {
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bicycle");
        for (OsmPrimitive member : members) {
            route.addMember(new RelationMember(member instanceof Node ? "guidepost" : "", member));
        }
        ds.addPrimitive(route);
        h = TestEditors.withoutConstructor(Helper.class);
        h.relation = route;
        h.members = route.getMembers();
        h.members.removeIf(m -> !m.isWay());
        h.memberTableModel = TestEditors.memberTable(route);
        h.memberTableModel.populate(route);
        h.waysAlreadyPresent = new HashMap<>();
        h.extraWaysToBeDeleted = new ArrayList<>();
        h.isThere = new HashMap<>();
        h.isWaythere = new HashMap<>();
        h.connectionTypeCalculator = new WayConnectionTypeCalculator();
        h.links = h.connectionTypeCalculator.updateLinks(h.members);
        RoutingHelperHarness.set(h, "pendingSplitParts", new ArrayList<Way>());
        RoutingHelperHarness.set(h, "mendedWays", new LinkedHashSet<Way>());
        h.journal = new HelperJournal().withVerbosity(() -> HelperJournal.Verbosity.BRIEF).withBubbles(text -> { });
        h.getListOfAllWays();
    }

    private List<OsmPrimitive> listed() {
        return IntStream.range(0, h.memberTableModel.getRowCount())
            .mapToObj(i -> (OsmPrimitive) h.memberTableModel.getValue(i).getMember()).toList();
    }

    @Test
    void theOfferedWayIsRemovedNotItsNeighbour() throws Exception {
        helperOn(post, first, second, third, fourth);
        h.members.forEach(m -> h.isWaythere.put(m.getWay(), 1));

        h.RemoveWayAfterSelection(new ArrayList<>(List.of(2)), 'A');

        assertEquals(List.of(post, first, second, fourth), listed());
        assertNotNull(h.isWaythere.get(first), "the first way was not removed");
        assertNull(h.isWaythere.get(third), "the removed way can be offered again");
    }

    @Test
    void aWayIsAddedRightAfterTheWhiteOne() throws Exception {
        helperOn(first, post, third, fourth);

        h.addNewWays(List.of(second), 1);

        assertEquals(List.of(first, post, third, second, fourth), listed());
    }

    @Test
    void theCurrentWayIsRemoved() throws Exception {
        helperOn(post, first, second, third);
        h.members.forEach(m -> m.getWay().getNodes().forEach(n -> h.isThere.put(n, 2)));
        h.currentIndex = 1;
        h.currentWay = second;

        h.removeCurrentEdge();

        assertEquals(List.of(post, first, third), listed());
    }

    @Test
    void theNextWayStaysWhenTheRouteTurnsOffEarlier() throws Exception {
        helperOn(first, third, fourth);
        h.currentNode = b;

        h.getNextWayAfterBackTrackSelection(side);

        assertEquals(List.of(first, side, third, fourth), listed());
        assertEquals(listed(), h.members.stream().map(RelationMember::getMember).toList());
        assertEquals(4, h.links.size());
    }

    @Test
    void theGuidepostsStayWhenAWayIsSplit() throws Exception {
        Way whole = way(6, c, d, e);
        helperOn(first, second, post, whole);
        h.currentIndex = 2;
        h.currentNode = d;
        h.previousCurrentNode = e;
        // the relation editor reads the relation again when the split changes it
        UndoRedoHandler.CommandQueueListener editor = (undo, redo) -> h.memberTableModel.populate(h.relation);
        UndoRedoHandler.getInstance().addCommandQueueListener(editor);
        try {
            Way kept = h.findWayAfterChunk(whole);
            assertEquals(List.of(c, d), kept.getNodes());
            assertEquals(List.of(first, second, post, kept), listed());
        } finally {
            UndoRedoHandler.getInstance().removeCommandQueueListener(editor);
        }
    }

    @Test
    void theNextQuestionComesAtOnce() throws Exception {
        helperOn(first, third);
        h.currentWay = first;
        h.currentNode = b;
        h.wayToReachAfterGap = third;

        assertTimeout(Duration.ofSeconds(2), () -> h.getNextWayAfterSelection(List.of(second)));

        assertEquals(List.of(first, second, third), listed());
    }

    @Test
    void theFirstWayOfTheRouteIsSplit() throws Exception {
        Way whole = way(6, b, c, d);
        helperOn(whole, post, fourth);
        Way part = way(7, c, d);

        h.keepOnlyPart(part, List.of(whole, part));

        assertEquals(List.of(post, part, fourth), listed());
        assertEquals(List.of(part, fourth), ways());
        assertEquals(2, h.links.size());
    }

    @Test
    void theOnlyWayOfTheRouteIsSplit() throws Exception {
        Way whole = way(6, b, c, d);
        helperOn(post, whole);
        Way part = way(7, c, d);

        h.keepOnlyPart(part, List.of(whole, part));

        assertEquals(List.of(post, part), listed());
        assertEquals(List.of(part), ways());
    }

    @Test
    void theWayThatLeavesTheTrackIsRemovedNotItsNeighbour() throws Exception {
        Node far = node(8, 4.002);
        far.setCoor(new LatLon(50.01, 4.002));
        Way detour = way(6, b, far, d);
        helperOn(post, first, detour, fourth);
        h.wayToReachAfterGap = fourth;
        followTrack();

        h.alignMembersWithTrack();

        assertEquals(List.of(post, first, fourth), listed());
        assertEquals(List.of(first, fourth), ways());
        assertEquals(2, h.links.size());
    }

    @Test
    void waysListedBackwardsAreTurnedAroundBehindTheGuidepost() throws Exception {
        helperOn(post, fourth, third, second, first);
        followTrack();

        h.alignMembersWithTrack();

        assertEquals(List.of(post, first, second, third, fourth), listed());
        assertEquals(List.of(first, second, third, fourth), ways());
    }

    /** A choice that lies on a longer way splits it, also when the route has that way already. */
    @Test
    void theEditorKeepsItsRowsWhenAChosenWayIsSplit() throws Exception {
        Way whole = way(6, b, c, d);
        helperOn(first, post, third, whole, fourth);
        h.currentWay = first;
        h.currentNode = b;
        h.wayToReachAfterGap = third;
        Way piece = new Way();
        piece.setNodes(List.of(b, c));
        // the relation editor reads the relation again when the split changes it
        UndoRedoHandler.CommandQueueListener editor = (undo, redo) -> h.memberTableModel.populate(h.relation);
        UndoRedoHandler.getInstance().addCommandQueueListener(editor);
        try {
            h.getNextWayAfterSelection(List.of(piece));
        } finally {
            UndoRedoHandler.getInstance().removeCommandQueueListener(editor);
        }

        assertEquals(ways(), listed().stream().filter(p -> p != post).toList());
        assertEquals(List.of(b, c), ((Way) ways().get(1)).getNodes());
    }

    private void followTrack() throws Exception {
        RoutingHelperHarness.set(h, "gpxGuide", new GpxGuide(new TrackEntry("gpx",
            List.of(a.getCoor(), b.getCoor(), c.getCoor(), d.getCoor(), e.getCoor()))));
        RoutingHelperHarness.set(h, "autoFillAfter", new HashSet<Way>());
    }

    private List<OsmPrimitive> ways() {
        return h.members.stream().map(RelationMember::getMember).toList();
    }
}
