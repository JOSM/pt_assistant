// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.KeyEvent;
import java.awt.event.KeyListener;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import javax.swing.SwingUtilities;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.ChangeMembersCommand;
import org.openstreetmap.josm.command.SplitWayCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.RelationMemberData;
import org.openstreetmap.josm.data.osm.User;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.history.History;
import org.openstreetmap.josm.data.osm.history.HistoryDataSet;
import org.openstreetmap.josm.data.osm.history.HistoryRelation;
import org.openstreetmap.josm.data.osm.history.HistoryWay;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionTypeCalculator;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.io.OsmTransferException;
import org.openstreetmap.josm.plugins.pt_assistant.TestEditors;
import org.openstreetmap.josm.plugins.pt_assistant.TestFiles;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.WayBackFinder.Piece;
import org.openstreetmap.josm.plugins.pt_assistant.data.RouteHistory;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Step;
import org.openstreetmap.josm.plugins.pt_assistant.data.TravelMode;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel.ChoiceOption;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;
import org.openstreetmap.josm.testutils.annotations.Main;
import org.openstreetmap.josm.testutils.annotations.Projection;

/** A mapper adds the way back of cycle highway F18 at the station of Willebroek with the routing helper. */
@Main
@Projection
class BicycleWayBackTest {
    private static final char ESCAPE = '\u238B';
    /** The first and the last member at the station that is only taken there, and the last one that is only taken back. */
    private static final int FIRST_THERE = 85;
    private static final int LAST_THERE = 90;
    private static final int LAST_BACK = 95;
    /** IJzerenwegstraat. */
    private static final long BACK_STREET = 83834601;
    /** A cycleway with oneway=yes that the route takes in both directions. */
    private static final long ODD_CYCLEWAY = 660853372;

    /** The helper without a relation editor; it keeps the question that it shows. */
    private static class Helper extends PersonalTransportMendRelationAction {
        private String question;
        private List<Way> white;
        private List<List<Piece>> paths;
        private IntConsumer chosen;
        private List<ChoiceOption> actions;
        private List<Node> downloaded;
        private Runnable afterDownload;
        private int ended;
        private int gaps;
        private boolean paused;
        private boolean onMap;
        private int splitsAllowed;
        /** Whether the walk goes on where nothing has to be downloaded. */
        private boolean walks;
        private List<Integer> removal;
        private RouteHistory.Source source;

        Helper() {
            super(null);
        }

        @Override
        void ask(String text, List<Way> white, List<List<Piece>> offered, IntConsumer onChoice,
                List<ChoiceOption> others) {
            if (onMap) {
                super.ask(text, white, offered, onChoice, others);
            }
            question = text;
            this.white = white;
            paths = offered;
            chosen = onChoice;
            actions = others;
        }

        void press(char key) {
            Runnable action = actions.stream().filter(a -> a.key() == key).findFirst().orElseThrow().onSelect();
            question = null;
            action.run();
        }

        void choose(int number) {
            question = null;
            chosen.accept(number);
        }

        @Override
        public void save() {
            Relation edited = new Relation(relation);
            memberTableModel.applyToRelation(edited);
            if (!edited.getMembers().equals(relation.getMembers())) {
                UndoRedoHandler.getInstance().add(new ChangeMembersCommand(relation, edited.getMembers()));
            }
            edited.setMembers(null);
        }

        @Override
        RouteHistory.Source historySource() {
            return source;
        }

        @Override
        void reloadEditor() {
            memberTableModel.populate(relation);
        }

        @Override
        SplitWayCommand splitMember(Supplier<SplitWayCommand> split) {
            return splitsAllowed-- > 0 ? super.splitMember(split) : null;
        }

        @Override
        void downloadParentWays(List<Node> nodes, String label, Runnable next) {
            downloaded.addAll(nodes);
            afterDownload = next;
        }

        @Override
        void downloadAreaAroundWay(Way way) {
            // the walk goes on without a question
            ended++;
            if (walks) {
                callNextWay(++currentIndex);
            }
        }

        @Override
        void findNextWayBeforeDownload(Way way, Node node) {
            history().askAtGap(way, wayToReachAfterGap, List.of(node), () -> {
                gaps++;
                ended++;
            });
        }

        @Override
        void findNextWayBeforeDownload(Way way, Node node1, Node node2) {
            history().askAtGap(way, wayToReachAfterGap, List.of(node1, node2), () -> gaps++);
        }

        @Override
        void downloadAreaBeforeRemovalOption(List<Way> ways, List<Integer> indices) {
            removal.addAll(indices);
        }

        @Override
        void pause() {
            paused = true;
        }
    }

    private DataSet data;
    private Relation route;
    private List<RelationMember> repaired;
    private Helper h;

    @BeforeEach
    void drawTheWayThere() throws Exception {
        UndoRedoHandler.getInstance().clean();
        data = TestFiles.importOsmFile(TestFiles.F18_AFTER(), "after");
        route = (Relation) data.getPrimitiveById(13030631, OsmPrimitiveType.RELATION);
        repaired = route.getMembers();
        List<RelationMember> drawn = new ArrayList<>(repaired.subList(0, FIRST_THERE));
        repaired.subList(FIRST_THERE, LAST_THERE + 1).forEach(m -> drawn.add(new RelationMember("", m.getMember())));
        drawn.addAll(repaired.subList(LAST_BACK + 1, repaired.size()));
        route.setMembers(drawn);
        way(ODD_CYCLEWAY).put("oneway", null);
        helper();
    }

    private void helper() throws Exception {
        h = TestEditors.withoutConstructor(Helper.class);
        h.relation = route;
        h.members = route.getMembers();
        h.memberTableModel = TestEditors.memberTable(route);
        h.memberTableModel.populate(route);
        h.waysAlreadyPresent = new HashMap<>();
        h.extraWaysToBeDeleted = new ArrayList<>();
        h.isThere = new HashMap<>();
        h.isWaythere = new HashMap<>();
        h.connectionTypeCalculator = new WayConnectionTypeCalculator();
        h.links = h.connectionTypeCalculator.updateLinks(h.members);
        h.downloaded = new ArrayList<>();
        h.removal = new ArrayList<>();
        h.splitsAllowed = Integer.MAX_VALUE;
        RoutingHelperHarness.set(h, "pendingSplitParts", new ArrayList<Way>());
        RoutingHelperHarness.set(h, "mendedWays", new LinkedHashSet<Way>());
        RoutingHelperHarness.set(h, "previewSources", new HashMap<Way, Way>());
        RoutingHelperHarness.set(h, "candidateEntries", new HashMap<Way, Node>());
        h.journal = new HelperJournal().withVerbosity(() -> HelperJournal.Verbosity.BRIEF).withBubbles(text -> { });
        h.currentIndex = LAST_THERE;
    }

    private Way way(long id) {
        return (Way) data.getPrimitiveById(id, OsmPrimitiveType.WAY);
    }

    private static boolean uses(List<Piece> path, Way way) {
        return path.stream().anyMatch(p -> p.way().equals(way));
    }

    private int withStreet() {
        return IntStream.range(0, h.paths.size()).filter(i -> uses(h.paths.get(i), way(BACK_STREET))).findFirst().orElseThrow();
    }

    @Test
    void theHelperAsksWhereTheDirectionsJoinAgain() {
        h.callNextWay(LAST_THERE);

        assertTrue(h.question.contains("no other way back"), h.question);
        assertEquals(List.of(true, false), h.paths.stream().map(p -> uses(p, way(BACK_STREET))).toList(),
            "along IJzerenwegstraat, or back through Guido Gezellestraat");
        for (List<Piece> path : h.paths) {
            assertTrue(h.members.get(LAST_THERE + 1).getWay().containsNode(path.get(0).from()));
            for (Piece piece : path) {
                List<Node> nodes = piece.way().getNodes();
                boolean forward = nodes.indexOf(piece.from()) < nodes.indexOf(piece.to());
                Step step = new Step(piece.way(), forward ? nodes.get(0) : nodes.get(nodes.size() - 1));
                assertFalse(ThereAndBack.isAgainstOneway(TravelMode.BICYCLE, step),
                    "against the oneway direction of " + piece.way());
            }
        }
    }

    @Test
    void theChosenWayBackGetsItsRolesAndPlaces() {
        h.callNextWay(LAST_THERE);
        h.choose(withStreet());

        assertEquals(repaired, route.getMembers());
        assertEquals(repaired, h.members);
        assertEquals(LAST_BACK + 1, h.currentIndex);
        assertTrue(h.journal().isFinished(), "the walk went on to the end of the route, which is near");
    }

    @Test
    void theQuestionIsOnTheMapUntilItIsAnswered() {
        OsmDataLayer layer = new OsmDataLayer(data, OsmDataLayer.createNewName(), null);
        MainApplication.getLayerManager().addLayer(layer);
        try {
            h.onMap = true;
            h.callNextWay(LAST_THERE);
            assertNotNull(panel());
            assertEquals(1, drawings());
            type((char) ('A' + withStreet()));

            assertEquals(repaired, route.getMembers());
            assertEquals(0, drawings());
        } finally {
            RoutingHelperChoicePanel.hideFromMap();
            MainApplication.getLayerManager().removeLayer(layer);
        }
    }

    private static RoutingHelperChoicePanel panel() {
        return MainApplication.getMap().getTopPanel(RoutingHelperChoicePanel.class);
    }

    private static long drawings() {
        return MainApplication.getMap().mapView.getTemporaryLayers().stream()
            .filter(MendRelationOverlay.Drawing.class::isInstance).count();
    }

    private static void type(char key) {
        MapView map = MainApplication.getMap().mapView;
        KeyEvent event = new KeyEvent(map, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.getExtendedKeyCodeForChar(key), key);
        for (KeyListener listener : map.getKeyListeners()) {
            listener.keyPressed(event);
        }
    }

    @Test
    void theWayBackIsDrawn() {
        h.callNextWay(LAST_THERE);
        h.press('M');
        List<RelationMember> back = new ArrayList<>(repaired.subList(LAST_THERE + 1, LAST_BACK + 1));
        for (int turn = 0; turn < 30 && h.question != null; turn++) {
            int next = IntStream.range(0, h.paths.size())
                .filter(i -> back.stream().anyMatch(m -> uses(h.paths.get(i), m.getWay()))).findFirst().orElseThrow();
            h.choose(next);
        }

        assertEquals(repaired, route.getMembers());
    }

    @Test
    void nothingChangesBeforeAWayBackIsChosen() {
        List<RelationMember> before = route.getMembers();
        h.callNextWay(LAST_THERE);
        h.press('M');
        h.choose(0);
        h.press('Q');
        h.press(ESCAPE);

        assertTrue(h.question.contains("no other way back"), h.question);
        h.press(ESCAPE);
        assertTrue(h.paused);
        assertEquals(before, route.getMembers());
        assertEquals(before, h.members);
    }

    @Test
    void theQuestionWaitsUntilTheEndOfTheRoute() {
        // Veert is the last way of the route
        h.callNextWay(LAST_THERE);
        h.press('N');
        assertEquals(1, h.ended, "the walk goes on");
        h.callNextWay(LAST_THERE);
        assertEquals(2, h.ended, "it does not ask at the same place again");
        h.currentIndex = LAST_THERE + 1;
        h.callNextWay(LAST_THERE + 1);

        assertTrue(h.question.startsWith("The route ends here"), h.question);
        assertFalse(h.journal().isFinished());
        h.press('N');
        assertTrue(h.journal().isFinished());
    }

    @Test
    void aOnewayThatPeopleRideBothWaysIsNoReasonForAWayBack() {
        Way odd = way(ODD_CYCLEWAY);
        odd.put("oneway", "yes");
        int at = h.members.stream().map(RelationMember::getMember).toList().indexOf(odd);
        h.currentIndex = at;
        h.callNextWay(at);
        assertTrue(h.question.contains("no other way back"), h.question);
        h.press('K');

        h.currentIndex = LAST_THERE;
        h.callNextWay(LAST_THERE);
        h.choose(withStreet());
        assertEquals(repaired, route.getMembers());
    }

    @Test
    void routesThatAreRiddenOneWayRoundHaveNoWayBack() {
        route.put("roundtrip", "yes");
        h.callNextWay(LAST_THERE);
        assertEquals(1, h.ended);
    }

    @Test
    void aRoadThatWasMissingIsDownloadedAndProposed() throws Exception {
        h.onFly = true;
        RoutingHelperHarness.set(data, "dataSources", new java.util.concurrent.CopyOnWriteArrayList<>());
        Way street = way(BACK_STREET);
        List<Node> nodes = street.getNodes();
        data.removePrimitive(street);
        h.source = new OldVersions();
        h.callNextWay(LAST_THERE);
        waitForHistory(() -> !h.downloaded.isEmpty());

        assertNull(h.question, "it downloads first");
        assertTrue(h.downloaded.contains(nodes.get(0)), "at the end of the missing street");
        street.setNodes(nodes);
        data.addPrimitive(street);
        for (int i = 0; i < 5 && h.question == null; i++) {
            int places = h.downloaded.size();
            h.afterDownload.run();
            waitForHistory(() -> h.question != null || h.downloaded.size() > places);
        }
        h.choose(withStreet());
        assertEquals(repaired, route.getMembers());
        assertEquals(new HashSet<>(h.downloaded).size(), h.downloaded.size(), "no place is asked for twice");
    }

    @Test
    void aCircleThatWasDrawnGetsItsRoles() throws Exception {
        // the way there, and at once the way back in the riding direction
        List<RelationMember> circle = new ArrayList<>(route.getMembers().subList(0, LAST_THERE + 1));
        for (int i = LAST_BACK; i > LAST_THERE; i--) {
            circle.add(new RelationMember("", repaired.get(i).getMember()));
        }
        circle.addAll(repaired.subList(LAST_BACK + 1, repaired.size()));
        route.setMembers(circle);
        helper();
        Node part = ThereAndBack.of(route, repaired).splits().get(3).part();

        assertTrue(h.closeCircle(LAST_BACK, part));
        assertEquals(repaired, route.getMembers());
    }

    /** Starts the helper on another route, whose members have no role; {@code last} is the last way of the way there. */
    private void helperOn(DataSet ds, int last, Way... ways) throws Exception {
        Relation other = new Relation();
        other.put("type", "route");
        other.put("route", "bicycle");
        List.of(ways).forEach(w -> other.addMember(new RelationMember("", w)));
        ds.addPrimitive(other);
        data = ds;
        route = other;
        helper();
        h.currentIndex = last;
    }

    private static Way oneway(DataSet ds, Node... nodes) {
        Way way = way(ds, nodes);
        way.put("oneway", "yes");
        return way;
    }

    /** What the relation editor does when the relation changes: it reads the members again. */
    private void whileTheEditorFollows(Runnable work) {
        UndoRedoHandler.CommandQueueListener editor = (undo, redo) -> h.memberTableModel.populate(route);
        UndoRedoHandler.getInstance().addCommandQueueListener(editor);
        try {
            work.run();
        } finally {
            UndoRedoHandler.getInstance().removeCommandQueueListener(editor);
        }
    }

    private List<List<Node>> nodesOfRoute() {
        return route.getMembers().stream().map(m -> m.getWay().getNodes()).toList();
    }

    private List<String> roles() {
        return route.getMembers().stream().map(RelationMember::getRole).toList();
    }

    private final DataSet small = new DataSet();
    private final Node a = node(small, 50, 4);
    private final Node b = node(small, 50, 4.001);
    private final Node c = node(small, 50, 4.002);
    private final Node d = node(small, 50, 4.003);
    private final Node e = node(small, 50, 4.004);
    private final Node side = node(small, 50.0005, 4.002);

    @Test
    void aWayThatIsOnlyTakenForAPartIsSplit() throws Exception {
        Way around = way(small, d, side, b);
        helperOn(small, 1, way(small, a, b, c), oneway(small, c, d), way(small, d, e));
        whileTheEditorFollows(() -> {
            h.callNextWay(1);
            assertEquals(1, h.paths.size());
            h.choose(0);
        });

        assertEquals(List.of(List.of(a, b), List.of(b, c), List.of(c, d), List.of(d, side, b), List.of(d, e)), nodesOfRoute());
        assertEquals(List.of("", "forward", "forward", "forward", ""), roles());
        assertEquals(around, route.getMember(3).getWay());
        assertEquals(route.getMembers(), h.members);
    }

    @Test
    void theWayBackIsUndone() throws Exception {
        way(small, d, side, b);
        helperOn(small, 1, way(small, a, b, c), oneway(small, c, d), way(small, d, e));
        List<RelationMember> before = route.getMembers();
        int ways = small.getWays().size();
        whileTheEditorFollows(() -> {
            h.callNextWay(1);
            h.choose(0);
            assertEquals(5, route.getMembersCount());
            UndoRedoHandler.getInstance().undo(UndoRedoHandler.getInstance().getUndoCommands().size());
        });

        assertEquals(before, route.getMembers());
        assertEquals(List.of(List.of(a, b, c), List.of(c, d), List.of(d, e)), nodesOfRoute());
        assertEquals(ways, small.getWays().stream().filter(w -> !w.isDeleted()).count());
    }

    @Test
    void nothingChangesWhenAWayCannotBeSplit() throws Exception {
        // the street of the way back goes on behind both places where it meets the route
        way(small, node(small, 50.0004, 4.0035), d, side, b, node(small, 50.0004, 4.0005));
        helperOn(small, 1, way(small, a, b, c), oneway(small, c, d), way(small, d, e));
        List<RelationMember> before = route.getMembers();
        h.splitsAllowed = 1;
        whileTheEditorFollows(() -> {
            h.callNextWay(1);
            h.choose(0);
        });

        assertTrue(h.question.startsWith("A way could not be split"), h.question);
        assertEquals(before, route.getMembers());
        assertEquals(List.of(List.of(a, b, c), List.of(c, d), List.of(d, e)), nodesOfRoute());
        assertEquals(before, h.members);
    }

    @Test
    void aWayThatTheRouteUsesTwiceIsNotSplit() throws Exception {
        way(small, d, side, b);
        Way twice = way(small, a, b, c);
        Way last = way(small, d, e);
        helperOn(small, 1, twice, oneway(small, c, d), last, way(small, e, node(small, 50.002, 4.002), a), twice);
        way(small, side, a);
        h.callNextWay(1);
        h.choose(0);

        assertEquals(2, route.getMembers().stream().filter(m -> m.getMember().equals(twice)).count());
        assertEquals(List.of(a, b, c), twice.getNodes());
    }

    @Test
    void theDirectionsPartBeforeARoundabout() throws Exception {
        Node east = node(small, 50, 4.0025);
        Node south = node(small, 49.9998, 4.0022);
        Way ring = way(small, c, south, east, node(small, 50.0002, 4.0022), c);
        ring.put("junction", "roundabout");
        Way first = way(small, a, b);
        Way in = oneway(small, b, c);
        Way out = oneway(small, east, d);
        Way last = way(small, d, e);
        Way around = way(small, d, side, b);
        helperOn(small, 3, first, in, ring, out, last);
        h.callNextWay(3);
        assertTrue(h.actions.stream().anyMatch(o -> o.label().contains("along them")), "both oneway streets");
        h.choose(0);

        assertEquals(List.of(new RelationMember("", first), new RelationMember("forward", in), new RelationMember("forward", ring),
            new RelationMember("forward", out), new RelationMember("forward", around), new RelationMember("", last)), route.getMembers());
        assertEquals(List.of(), problems());
    }

    @Test
    void bothDirectionsUseTheRoundabout() throws Exception {
        Node east = node(small, 50, 4.0025);
        Node south = node(small, 49.9998, 4.0022);
        Node north = node(small, 50.0002, 4.0022);
        Way ring = way(small, c, south, east, north, c);
        ring.put("junction", "roundabout");
        Way first = way(small, a, b);
        Way in = oneway(small, b, c);
        Way out = oneway(small, east, d);
        Way last = way(small, d, e);
        Way backIn = oneway(small, d, north);
        Way backOut = oneway(small, south, b);
        helperOn(small, 3, first, in, ring, out, last);
        h.callNextWay(3);
        h.choose(0);

        assertEquals(List.of(new RelationMember("", first), new RelationMember("forward", in), new RelationMember("forward", backOut),
            new RelationMember("", ring), new RelationMember("forward", out), new RelationMember("forward", backIn),
            new RelationMember("", last)), route.getMembers());
        assertEquals(List.of(), problems());
        assertEquals(5, ring.getNodesCount(), "the ring is not split");
    }

    private List<Integer> problems() {
        ThereAndBack read = ThereAndBack.of(route, route.getMembers());
        return IntStream.range(0, route.getMembersCount()).filter(i -> !read.problems(i).isEmpty()).boxed().toList();
    }

    /** The whole route as it was before it was repaired, with everything downloaded. */
    private void helperOnBefore() throws Exception {
        Relation before = (Relation) TestFiles.importOsmFile(TestFiles.F18_BEFORE(), "before")
            .getPrimitiveById(route.getPrimitiveId());
        route.setMembers(before.getMembers().stream().map(m -> new RelationMember(m.getRole(),
            data.getPrimitiveById(m.getUniqueId(), OsmPrimitiveType.WAY))).toList());
        way(ODD_CYCLEWAY).put("oneway", "yes");
        helper();
        h.walks = true;
        h.currentIndex = 0;
    }

    private long unique(int from, int to) {
        return route.getMembers().subList(from, to).stream().map(RelationMember::getMember).distinct().count();
    }

    @Test
    void nothingThatBelongsInTheRouteIsProposedForRemoval() throws Exception {
        helperOnBefore();
        List<RelationMember> before = route.getMembers();
        h.callNextWay(0);

        // the crossing and Merkenveld are sorted without a question; the first one is about the odd cycleway
        assertTrue(h.question.contains("no other way back"), h.question);
        assertEquals(way(ODD_CYCLEWAY), h.currentWay);
        assertEquals(List.of(), h.removal);
        assertEquals(repaired.subList(0, 82), route.getMembers().subList(0, 82));
        assertEquals(before.size(), unique(0, route.getMembersCount()));
        h.press('N');
        assertEquals(1, h.gaps, "it stops where two ways are missing");

        // those are added; at the station the relation only has the way back
        h.insertMembers(List.of(repaired.get(82), repaired.get(83)), 81);
        h.currentNode = null;
        h.callNextWay(81);
        assertTrue(h.question.startsWith("People can only go back along"), h.question);
        assertEquals(List.of(), h.removal);
        h.choose(0);
        assertEquals(repaired.subList(86, 91), route.getMembers().subList(86, 91), "Stationsplein and Guido Gezellestraat");
        assertEquals(List.of("backward", "forward", "forward", "forward", "forward", "forward"), roles().subList(91, 97));
        assertEquals(List.of(), problems().stream().filter(p -> p > 82 && p < 97).toList());

        // the street behind the station goes on in one direction, and there is still the odd cycleway
        assertTrue(h.question.startsWith("The route ends here"), h.question);
        h.press('N');
        assertTrue(h.question.contains("no other way back"), h.question);
        assertEquals(way(ODD_CYCLEWAY), h.currentWay);
        assertFalse(h.journal().isFinished());
        h.press('N');
        assertTrue(h.journal().isFinished());
    }

    /** As at Kleine Amer on the F18: the cycleways for both directions join two ways after the oneway. */
    private List<Way> crossing() throws Exception {
        Node back = node(small, 49.9999, 4.0035);
        Node back2 = node(small, 49.9999, 4.0015);
        Way last = way(small, e, node(small, 50, 4.005));
        List<Way> ways = List.of(way(small, a, b), oneway(small, b, c), way(small, c, d), way(small, e, d), last,
            way(small, back2, b), way(small, back2, back), oneway(small, e, back), way(small, last.lastNode(), node(small, 50, 4.006)));
        helperOn(small, 0, ways.subList(0, 5).toArray(new Way[0]));
        h.walks = true;
        return ways;
    }

    @Test
    void theDirectionsCanJoinFurtherOn() throws Exception {
        List<Way> ways = crossing();
        h.callNextWay(0);
        assertEquals(List.of(ways.get(7), ways.get(6), ways.get(5)), h.paths.get(0).stream().map(Piece::way).toList());
        h.choose(0);

        assertEquals(List.of("", "forward", "forward", "backward", "forward", "backward", "forward", ""), roles());
        assertEquals(List.of(0, 1, 2, 3, 5, 6, 7, 4), route.getMembers().stream().map(m -> ways.indexOf(m.getWay())).toList());
        assertEquals(List.of(), problems());
        assertTrue(h.journal().isFinished());
    }

    @Test
    void theOnewayCanBeKeptUntilTheMapperSeesWhereTheDirectionsJoin() throws Exception {
        List<Way> ways = crossing();
        h.callNextWay(0);
        assertEquals(List.of(ways.get(1)), h.white);
        h.press('G');
        assertEquals(ways.subList(1, 3), h.white, "it grows with each way");
        h.press('G');
        assertEquals(ways.subList(1, 4), h.white);
        assertEquals(ways.subList(0, 5), route.getMembers().stream().map(RelationMember::getWay).toList());
        h.press('M');
        for (int turn = 0; turn < 5 && !h.journal().isFinished(); turn++) {
            h.choose(IntStream.range(0, h.paths.size()).filter(i -> !ways.subList(0, 5).contains(h.paths.get(i).get(0).way()))
                .findFirst().orElseThrow());
        }
        assertEquals(List.of("", "forward", "forward", "backward", "forward", "backward", "forward", ""), roles());
    }

    @Test
    void theOnewayCanBeRemoved() throws Exception {
        List<Way> ways = crossing();
        h.callNextWay(0);
        h.press('X');
        assertEquals(List.of(0, 2, 3, 4), route.getMembers().stream().map(m -> ways.indexOf(m.getWay())).toList());
        assertEquals(1, h.gaps, "the helper goes on at the gap");
        assertEquals(0, h.currentIndex);
        assertEquals(ways.get(2), h.wayToReachAfterGap);
    }

    private static final List<String> CROSSING_ROLES =
        List.of("", "forward", "forward", "backward", "forward", "backward", "forward", "", "");
    private static final List<Integer> CROSSING_ORDER = List.of(0, 1, 2, 3, 5, 6, 7, 4, 8);

    /** Starts at the crossing with these ways in the route, in this order, and with these roles. */
    private void helperAtCrossing(List<Way> ways, List<Integer> order, List<String> given) throws Exception {
        List<RelationMember> members = new ArrayList<>();
        for (int i = 0; i < order.size(); i++) {
            members.add(new RelationMember(given.isEmpty() ? "" : given.get(i), ways.get(order.get(i))));
            if (order.get(i) == 4) {
                members.add(new RelationMember("", ways.get(8)));
            }
        }
        route.setMembers(members);
        helper();
        h.walks = true;
        h.currentIndex = 0;
        h.callNextWay(0);
    }

    private void assertCrossingIsRight(List<Way> ways, String message) {
        assertEquals(CROSSING_ORDER, route.getMembers().stream().map(m -> ways.indexOf(m.getWay())).toList(), message);
        assertEquals(CROSSING_ROLES, roles(), message);
        assertEquals(route.getMembers(), h.members, message);
        assertTrue(h.journal().isFinished(), message);
    }

    /** The way there is in the route, and none, some or all of the ways back, anywhere in the list. */
    @Test
    void aPartOfTheWayBackCanBeInTheRouteAlready() throws Exception {
        List<Way> ways = crossing();
        // another way back that is as short: what the route has already decides
        way(small, ways.get(7).lastNode(), ways.get(5).firstNode());
        List<List<Integer>> parts = List.of(List.of(), List.of(5), List.of(6), List.of(7), List.of(5, 6), List.of(6, 7), List.of(7, 6),
            List.of(5, 7), List.of(5, 6, 7), List.of(7, 5, 6));
        for (List<Integer> part : parts) {
            for (int at = 1; at <= 5; at++) {
                List<Integer> order = new ArrayList<>(List.of(0, 1, 2, 3, 4));
                order.addAll(at, part);
                helperAtCrossing(ways, order, List.of());
                if (h.question != null) {
                    assertTrue(h.question.contains("no other way back"), order + h.question);
                    if (part.isEmpty()) {
                        h.choose(IntStream.range(0, h.paths.size()).filter(i -> uses(h.paths.get(i), ways.get(6))).findFirst().orElse(0));
                        break;
                    }
                    h.choose(0);
                }
                if (part.contains(6)) {
                    assertCrossingIsRight(ways, order.toString());
                } else {
                    assertEquals(List.of(), problems(), () -> order + " " + route.getMembers().stream()
                        .map(m -> ways.indexOf(m.getWay()) + m.getRole()).toList());
                    assertEquals(route.getMembersCount(), unique(0, route.getMembersCount()), order.toString());
                    assertTrue(h.journal().isFinished(), order.toString());
                }
                assertEquals(List.of(), h.removal, order.toString());
            }
        }
    }

    /** The same the other way round: the way back is there, and a part of the way there. */
    @Test
    void aPartOfTheWayThereCanBeInTheRouteAlready() throws Exception {
        List<Way> ways = crossing();
        for (List<Integer> part : List.of(List.<Integer>of(), List.of(1), List.of(2), List.of(3), List.of(1, 2), List.of(3, 2),
                List.of(3, 1))) {
            for (int at = 1; at <= 5; at++) {
                List<Integer> order = new ArrayList<>(List.of(0, 5, 6, 7, 4));
                order.addAll(at, part);
                helperAtCrossing(ways, order, List.of());
                assertTrue(h.question != null && h.question.contains("Which way do they go there"), order + h.question);
                h.choose(0);
                assertCrossingIsRight(ways, order.toString());
                assertEquals(List.of(), h.removal, order.toString());
            }
        }
    }

    /** Whatever copies there are, each way is there once in the end. */
    @Test
    void waysThatAreInTheRouteTwiceAreTakenOut() throws Exception {
        List<Way> ways = crossing();
        for (List<Integer> order : List.of(List.of(0, 1, 2, 3, 5, 6, 7, 4, 6), List.of(0, 1, 2, 3, 5, 6, 7, 4, 7, 6, 5),
                List.of(0, 1, 2, 3, 4, 2, 3), List.of(0, 0, 1, 2, 3, 4), List.of(0, 1, 2, 1, 3, 4), List.of(0, 7, 1, 2, 3, 4, 7))) {
            helperAtCrossing(ways, order, List.of());
            if (h.question != null) {
                h.choose(0);
            }
            assertCrossingIsRight(ways, order.toString());
        }
    }

    @Test
    void theRolesOfAStretchThatIsNotCompleteAreUsed() throws Exception {
        List<Way> ways = crossing();
        helperAtCrossing(ways, List.of(0, 1, 2, 3, 4), List.of("", "forward", "forward", "backward", ""));
        assertTrue(h.question.contains("no other way back"), h.question);
        h.choose(0);
        assertCrossingIsRight(ways, "there");

        helperAtCrossing(ways, List.of(0, 1, 2, 3, 6, 4), List.of("", "forward", "forward", "backward", "backward", ""));
        assertTrue(h.question.contains("missing in the way back"), h.question);
        assertEquals(List.of(ways.get(4), ways.get(6)), h.white);
        h.choose(0);
        assertTrue(h.question.contains("missing in the way back"), h.question);
        assertEquals(List.of(ways.get(6), ways.get(0)), h.white);
        h.choose(0);
        assertCrossingIsRight(ways, "there, and a part of the way back");

        // no street is oneway: only the roles tell that people ride back over it
        ways.forEach(w -> w.put("oneway", null));
        helperAtCrossing(ways, List.of(0, 5, 6, 7, 4), List.of("", "forward", "backward", "forward", ""));
        assertTrue(h.question.contains("Which way do they go there"), h.question);
        h.choose(0);
        assertCrossingIsRight(ways, "back");
    }

    @Test
    void aSideRoadIsNotTakenForTheOtherDirection() throws Exception {
        List<Way> ways = new ArrayList<>(crossing());
        ways.add(way(small, d, node(small, 50.001, 4.003)));
        helperAtCrossing(ways, List.of(0, 1, 2, 9, 3, 4), List.of());
        h.choose(0);
        assertTrue(h.question.contains("the route does not go on over it"), h.question);
        assertEquals(List.of(ways.get(9)), h.white);
        h.press('N');
        assertTrue(h.journal().isFinished());
        assertEquals(10, route.getMembersCount());

        helperAtCrossing(ways, List.of(0, 1, 2, 9, 3, 4), List.of());
        h.choose(0);
        h.press('X');
        assertCrossingIsRight(ways, "removed");
    }

    /** Two streets without a oneway or a role: it is not clear which one goes there. Then nothing changes. */
    @Test
    void aCircleWithoutADirectionStaysAsItIs() throws Exception {
        List<Way> ways = crossing();
        ways.forEach(w -> w.put("oneway", null));
        helperAtCrossing(ways, List.of(0, 1, 2, 3, 7, 6, 5, 4), List.of());
        assertEquals(List.of(0, 1, 2, 3, 7, 6, 5, 4, 8), route.getMembers().stream().map(m -> ways.indexOf(m.getWay())).toList());
        assertNull(h.question);
    }

    private void helperWith(int at, RelationMember... members) throws Exception {
        helperOn(small, at);
        route.setMembers(List.of(members));
        helper();
        h.walks = true;
        h.currentIndex = at;
        h.callNextWay(at);
    }

    private static RelationMember member(String role, Way way) {
        return new RelationMember(role, way);
    }

    private void assertNothingHappened(RelationMember... members) {
        assertEquals(List.of(members), route.getMembers());
        assertEquals(List.of(), h.removal);
        assertNull(h.question);
        assertTrue(h.journal().isFinished());
    }

    @Test
    void aSplitThatIsNotDownloadedForAPartStaysAsItIs() throws Exception {
        RelationMember[] members = {member("", way(small, a, b)), member("forward", way(small, b, c)),
            member("forward", way(small, c, d)), member("forward", way(small, side, b)), member("forward", new Way(12345)),
            member("", way(small, d, e)), member("", way(small, e, node(small, 50, 4.005)))};
        small.addPrimitive(members[4].getWay());
        helperWith(0, members);
        assertNothingHappened(members);
        assertEquals(0, h.gaps);
    }

    @Test
    void aRouteThatEndsInTwoPlacesStaysAsItIs() throws Exception {
        Node far = node(small, 50.0005, 4.009);
        RelationMember[] members = {member("", way(small, a, b)), member("", way(small, b, c)), member("forward", way(small, c, d)),
            member("forward", way(small, d, e)), member("forward", way(small, side, c)), member("forward", way(small, far, side))};
        helperWith(0, members);
        assertNothingHappened(members);

        helperWith(0, List.of(members).subList(0, 5).toArray(new RelationMember[0]));
        assertNothingHappened(List.of(members).subList(0, 5).toArray(new RelationMember[0]));
    }

    @Test
    void aWayThatIsListedForBothDirectionsIsStillTakenBothWays() throws Exception {
        Way first = way(small, a, b);
        Way both = way(small, b, c);
        Way last = way(small, c, d);
        helperWith(0, member("", first), member("forward", both), member("backward", both), member("", last));
        assertNothingHappened(member("", first), member("", both), member("", last));
    }

    @Test
    void removingTheWayBackLeavesTheWaysThatWereThere() throws Exception {
        List<Way> ways = crossing();
        helperAtCrossing(ways, List.of(0, 1, 2, 3, 4, 6), List.of());
        List<RelationMember> before = route.getMembers();
        h.walks = false;
        h.choose(0);
        assertEquals(CROSSING_ORDER.subList(0, 7), route.getMembers().subList(0, 7).stream().map(m -> ways.indexOf(m.getWay())).toList());
        h.currentIndex = 6;
        h.removeCurrentEdge();

        assertEquals(before, route.getMembers());
        assertEquals(before, h.members);
        assertTrue(h.question.contains("no other way back"), h.question);
    }

    @Test
    void theWaysBeforeANewWayThereKeepTheirRole() throws Exception {
        Node mid = node(small, 50.0005, 4.0025);
        Way first = way(small, a, b);
        Way there = way(small, b, c);
        Way shared = way(small, c, d);
        Way back = oneway(small, e, d);
        Way last = way(small, e, node(small, 50, 4.005));
        way(small, d, mid, e);
        helperWith(0, member("", first), member("forward", there), member("", shared), member("", back), member("", last));
        assertTrue(h.question.contains("no other way back"), h.question);
        h.press('N');
        assertTrue(h.question.contains("Which way do they go there"), h.question);
        h.choose(0);

        assertEquals("forward", route.getMember(1).getRole());
        assertTrue(h.question != null && h.question.contains("no other way back"), "it asks again at the end: " + h.question);
        assertEquals(there, h.currentWay);
    }

    @Test
    void theCurrentWayStaysTheSameWhenWaysBeforeItGo() throws Exception {
        List<Way> ways = crossing();
        Way next = way(small, ways.get(8).lastNode(), node(small, 50, 4.007));
        // way 6 lies before the current one, the split comes after it
        List<RelationMember> members = new ArrayList<>(List.of(member("", ways.get(6)), member("", ways.get(0))));
        for (int i : List.of(1, 2, 3, 5, 7, 4, 8)) {
            members.add(member("", ways.get(i)));
        }
        members.add(member("", next));
        route.setMembers(members);
        helper();
        h.currentIndex = 1;
        assertEquals(0, h.tidier().tidy(1));
        assertEquals(ways.get(0), h.members.get(h.currentIndex).getWay());
    }

    @Test
    void whatTheMapperChoseIsCounted() throws Exception {
        List<Way> ways = crossing();
        helperAtCrossing(ways, List.of(0, 1, 2, 3, 4), List.of());
        h.choose(0);
        assertCrossingIsRight(ways, "chosen");
        String total = h.journal().entries().get(h.journal().entries().size() - 1).what();
        assertTrue(total.contains("3 ways added"), total);
    }

    /** What is after a gap is no side road. */
    @Test
    void theRouteAfterAGapStays() throws Exception {
        Way first = way(small, a, b);
        Way far = way(small, d, e);
        helperOn(small, 0, first, far);
        h.walks = true;
        h.callNextWay(0);
        assertEquals(1, h.gaps);
        assertEquals(List.of(first, far), route.getMembers().stream().map(RelationMember::getWay).toList());
    }

    @Test
    void theWayBackIsNotInTheRouteTwice() throws Exception {
        // the way back lies between two ways that join
        Way around = way(small, d, side);
        Way around2 = way(small, side, b);
        helperOn(small, 2, way(small, a, b), way(small, b, c), oneway(small, c, d), way(small, d, e),
            around2, around, way(small, e, node(small, 50, 4.005)));
        // what the sorter would do at once is left to the mapper here
        h.tidier().tidied().add(new HashSet<>(List.of(around, around2, h.members.get(1).getWay(), h.members.get(2).getWay())));
        h.callNextWay(2);
        h.choose(0);

        assertEquals(List.of("", "forward", "forward", "forward", "forward", "", ""), roles());
        assertEquals(7, unique(0, 7));
    }

    @Test
    void aWayThereIsSplitAndCanBeTakenAwayAgain() throws Exception {
        way(small, node(small, 50.0004, 4.0035), d, side, b, node(small, 50.0004, 4.0005));
        helperOn(small, 0, way(small, a, b), way(small, b, c), oneway(small, d, c), way(small, d, e));
        List<RelationMember> before = route.getMembers();
        h.walks = true;
        h.callNextWay(0);
        assertTrue(h.question.startsWith("People can only go back along"), h.question);
        h.choose(0);
        assertEquals(List.of("", "backward", "backward", "forward", ""), roles());
        assertEquals(List.of(d, side, b), route.getMember(1).getWay().getNodes());
        assertEquals(List.of(), problems());

        h.currentIndex = 3;
        h.currentNode = d;
        h.walks = false;
        h.removeCurrentEdge();
        assertEquals(before, route.getMembers());
        h.press('X');
        assertEquals(List.of(2), h.removal, "removing it is still possible");
    }

    /** The mapper adds a way back, while the route has a gap after it. */
    private List<RelationMember> wayBackBeforeAGap() throws Exception {
        way(small, d, side, b);
        Way far = way(small, node(small, 50, 4.01), node(small, 50, 4.011));
        helperOn(small, 2, way(small, a, b), way(small, b, c), oneway(small, c, d), far);
        List<RelationMember> before = route.getMembers();
        h.callNextWay(0);
        h.currentIndex = 2;
        h.currentNode = d;
        h.choicesOfMode().get(0).onSelect().run();
        h.choose(0);
        assertEquals(List.of("", "forward", "forward", "forward", ""), roles());
        assertEquals(h.members.get(h.currentIndex).getWay(), h.currentWay, "the white way is the current member");
        assertTrue(h.currentWay.isFirstLastNode(d), "it touches the place where the route goes on");
        return before;
    }

    @Test
    void removeTakesTheWholeWayBackAway() throws Exception {
        List<RelationMember> before = wayBackBeforeAGap();
        h.removeCurrentEdge();
        assertEquals(before, route.getMembers());
        assertEquals(2, h.currentIndex);

        // and then the last way of the way there, as before
        h.removeCurrentEdge();
        assertEquals(before.size() - 1, route.getMembersCount());
    }

    @Test
    void backtrackTakesTheWholeWayBackAway() throws Exception {
        List<RelationMember> before = wayBackBeforeAGap();
        h.backtrackCurrentEdge();
        assertEquals(before, route.getMembers());
    }

    private static Node node(DataSet ds, double lat, double lon) {
        Node node = new Node(new LatLon(lat, lon));
        ds.addPrimitive(node);
        return node;
    }

    private static Way way(DataSet ds, Node... nodes) {
        Way way = new Way();
        way.setNodes(List.of(nodes));
        way.put("highway", "residential");
        ds.addPrimitive(way);
        return way;
    }

    @Test
    void aCircleOfARouteThatIsRiddenOneWayRoundKeepsItsOrder() throws Exception {
        Way closing = way(small, d, side, b);
        helperOn(small, 0, way(small, a, b), way(small, b, c), way(small, c, d), closing, way(small, d, e));
        route.put("roundtrip", "yes");
        List<RelationMember> before = route.getMembers();
        assertFalse(h.closeCircle(3, b));
        assertEquals(before, route.getMembers());

        route.remove("roundtrip");
        assertTrue(h.closeCircle(3, b));
        assertEquals(List.of("", "forward", "forward", "forward", ""), roles());
    }

    /** The first and the last members of the stretches on F18 that are only taken there, and the last ones only taken back. */
    private static final int[][] SPLITS = {{25, 27, 28}, {41, 43, 47}, {55, 58, 60}, {FIRST_THERE, LAST_THERE, LAST_BACK}};

    private void helperWithMembers(List<RelationMember> members, int at) throws Exception {
        route.setMembers(members);
        helper();
        h.walks = true;
        h.currentIndex = at;
    }

    /** Whichever one or two ways are taken out of a stretch, the others keep their roles and their places. */
    @Test
    void onlyTheWaysThatAreMissingInAStretchAreAskedFor() throws Exception {
        for (int[] split : SPLITS) {
            for (int one = split[0]; one <= split[2]; one++) {
                for (int other = one; other <= split[2]; other++) {
                    List<RelationMember> members = new ArrayList<>(repaired);
                    members.removeAll(List.of(repaired.get(one), repaired.get(other)));
                    List<Way> gone = List.of(repaired.get(one).getWay(), repaired.get(other).getWay());
                    // at the place before the stretch, and where the mapper paused in the middle of it
                    for (int at : new int[] {split[0] - 1, split[1]}) {
                        String message = one + ", " + other + " at " + at;
                        helperWithMembers(members, at);
                        h.resume();
                        for (int turn = 0; turn < 3 && h.question != null; turn++) {
                            h.choose(IntStream.range(0, h.paths.size()).filter(i -> h.paths.get(i).stream()
                                .allMatch(p -> gone.contains(p.way()))).findFirst().orElse(0));
                        }
                        assertEquals(repaired, route.getMembers(), message);
                        assertEquals(List.of(), h.removal, message);
                        assertTrue(h.journal().isFinished(), message);
                    }
                }
            }
        }
    }

    @Test
    void aGapCanBeLeftAsItIs() throws Exception {
        List<RelationMember> members = new ArrayList<>(repaired);
        members.remove(44);
        helperWithMembers(members, 40);
        h.callNextWay(40);
        assertTrue(h.question.contains("missing in the way back"), h.question);
        h.press('N');

        assertEquals(members, route.getMembers());
        assertNull(h.question);
        assertTrue(h.journal().isFinished());
    }

    @Test
    void otherWaysCanBeChosenForAStretchWithAGap() throws Exception {
        List<RelationMember> members = new ArrayList<>(repaired);
        members.remove(44);
        helperWithMembers(members, 40);
        h.callNextWay(40);
        h.press('X');
        assertTrue(h.question.contains("no other way back"), h.question);
        h.choose(0);

        assertEquals(repaired, route.getMembers());
    }

    @Test
    void aStretchWithAChangedRoleIsSeenAfterAPause() throws Exception {
        List<RelationMember> members = new ArrayList<>(repaired);
        members.set(43, member(members.get(43).hasRole("forward") ? "backward" : "forward", members.get(43).getWay()));
        helperWithMembers(members, 44);
        h.resume();

        assertEquals(repaired, route.getMembers());
        assertTrue(h.journal().isFinished());
    }

    /** The route starts and ends at junctions with two nodes: a oneway leads from the one, and another one to the other. */
    @Test
    void theWayBackStartsAndEndsAtOtherNodesOfTheSameJunction() throws Exception {
        Node start = node(small, 50.0003, 4);
        Node finish = node(small, 50.0003, 4.004);
        for (Node n : List.of(a, start)) {
            n.put("rcn_ref", "60");
        }
        for (Node n : List.of(e, finish)) {
            n.put("rcn_ref", "61");
        }
        Way out = oneway(small, a, b);
        Way shared = way(small, b, c);
        Way more = way(small, c, d);
        Way in = oneway(small, d, e);
        Way backIn = oneway(small, b, start);
        Way backOut = oneway(small, finish, d);
        List<RelationMember> whole = List.of(member("forward", out), member("forward", backIn), member("", shared), member("", more),
            member("forward", in), member("forward", backOut));

        helperWith(0, member("", out), member("", shared), member("", more), member("", in));
        assertTrue(h.question.contains("no other way back"), h.question);
        h.choose(0);
        assertTrue(h.question.startsWith("The route ends here"), h.question);
        h.choose(0);
        assertEquals(whole, route.getMembers());
        assertEquals(List.of(), problems());
        assertTrue(h.journal().isFinished());

        // drawn by hand, from the other node
        helperWith(3, member("forward", out), member("forward", backIn), member("", shared), member("", more), member("", in));
        assertTrue(h.question.startsWith("The route ends here"), h.question);
        h.press('M');
        h.choose(0);
        assertEquals(whole, route.getMembers());

        // the same route is left as it is
        helperWith(0, whole.toArray(new RelationMember[0]));
        assertNothingHappened(whole.toArray(new RelationMember[0]));
    }

    @Test
    void waysInTheWrongOrderArePutInTheirPlaces() throws Exception {
        List<RelationMember> members = new ArrayList<>(repaired);
        members.add(41, members.remove(46));
        helperWithMembers(members, 40);
        h.callNextWay(40);

        assertEquals(repaired, route.getMembers());
        assertNull(h.question);
    }

    /** Takes one or two ways out of the stretch at the station, in a route that only has a part of its members. */
    private void assertGapsAreFilled(List<RelationMember> whole, int first, int count, Set<Integer> notCertain) throws Exception {
        for (int one = first; one < first + count; one++) {
            for (int other = one; other < first + count; other++) {
                List<RelationMember> members = new ArrayList<>(whole);
                List<RelationMember> gone = List.of(whole.get(one), whole.get(other));
                members.removeAll(gone);
                String message = one + ", " + other;
                helperWithMembers(members, 0);
                h.resume();
                for (int turn = 0; turn < 3 && h.question != null && h.question.contains("missing"); turn++) {
                    h.choose(IntStream.range(0, h.paths.size()).filter(i -> h.paths.get(i).stream()
                        .allMatch(p -> gone.stream().anyMatch(m -> m.getWay().equals(p.way())))).findFirst().orElse(0));
                }
                assertEquals(List.of(), h.removal, message);
                if (!notCertain.contains(one) && !notCertain.contains(other)) {
                    assertEquals(whole, route.getMembers(), message);
                    assertTrue(h.journal().isFinished(), message);
                }
            }
        }
    }

    /** What is next to the place where the directions join is not certain: the route can also end in two places. */
    @Test
    void waysThatAreMissingWhereTheRouteEndsAreAskedFor() throws Exception {
        List<RelationMember> whole = repaired.subList(80, LAST_BACK + 1);
        assertGapsAreFilled(whole, FIRST_THERE - 80, whole.size() - FIRST_THERE + 80, Set.of(LAST_THERE - 80, LAST_BACK - 80));
    }

    @Test
    void waysThatAreMissingWhereTheRouteStartsAreAskedFor() throws Exception {
        List<RelationMember> whole = repaired.subList(FIRST_THERE, repaired.size());
        assertGapsAreFilled(whole, 0, whole.size() - 1, Set.of(0, LAST_THERE + 1 - FIRST_THERE));
    }

    /** As at Veert, where the F18 ends: the way there and the way back touch halfway. */
    @Test
    void theDirectionsCanTouchOnTheirWay() throws Exception {
        Node touch = node(small, 50, 4.002);
        Node halfway = node(small, 50, 4.0015);
        Node north = node(small, 50.001, 4.001);
        Node north2 = node(small, 50.0013, 4.0015);
        Node far = node(small, 50, 4.004);
        Node south = node(small, 49.999, 4.003);
        List<RelationMember> whole = List.of(member("", way(small, a, b)), member("forward", oneway(small, b, halfway)),
            member("forward", oneway(small, halfway, touch)), member("forward", oneway(small, touch, far)),
            member("forward", oneway(small, north, b)), member("forward", oneway(small, north2, north)),
            member("forward", oneway(small, touch, north2)), member("forward", oneway(small, south, touch)),
            member("forward", oneway(small, far, south)));
        helperWith(0, whole.toArray(new RelationMember[0]));
        assertNothingHappened(whole.toArray(new RelationMember[0]));
        for (int gone : new int[] {1, 2, 4, 5, 6, 7}) {
            List<RelationMember> members = new ArrayList<>(whole);
            members.remove(gone);
            helperWith(0, members.toArray(new RelationMember[0]));
            assertTrue(h.question != null && h.question.contains(gone < 4 ? "missing in the way there" : "missing in the way back"),
                gone + h.question);
            h.choose(0);
            assertEquals(whole, route.getMembers(), "" + gone);
            assertNull(h.question);
        }
    }

    // ------------------------------------------------------------------ how the route was before

    private static final Instant OLD = Instant.parse("2026-11-01T12:00:00Z");
    private static final Instant NEWER = Instant.parse("2026-12-01T12:00:00Z");

    /** Old versions of the route; its ways did not change since, other than by what is put in {@link #ways}. */
    private final class OldVersions implements RouteHistory.Source {
        private final HistoryDataSet versions = new HistoryDataSet();
        private final Map<Long, HistoryWay> ways = new HashMap<>();
        private boolean isBroken;

        void add(int version, Instant time, List<RelationMember> members) {
            HistoryRelation relation = new HistoryRelation(route.getUniqueId(), version, true, User.getAnonymous(), 1, time);
            // the server does not know the new ones
            List<RelationMember> known = members.stream().filter(m -> !m.getMember().isNew()).toList();
            known.forEach(m -> relation.addMember(new RelationMemberData(m.getRole(), OsmPrimitiveType.WAY, m.getUniqueId())));
            versions.put(relation);
            for (RelationMember member : known) {
                ways.putIfAbsent(member.getUniqueId(), oldWay(member.getUniqueId(), member.getWay().getNodes()));
            }
        }

        private HistoryWay oldWay(long id, List<Node> nodes) {
            return new HistoryWay(id, 1, true, User.getAnonymous(), 1, OLD, nodes.stream().map(Node::getUniqueId).toList());
        }

        @Override
        public History history(OsmPrimitiveType type, long id) throws OsmTransferException {
            if (isBroken) {
                throw new OsmTransferException("no answer");
            } else if (type == OsmPrimitiveType.WAY && ways.containsKey(id)) {
                versions.put(ways.remove(id));
            }
            return versions.getHistory(id, type);
        }

        @Override
        public Map<Long, LatLon> nodes(Collection<Long> ids) {
            return Map.of();
        }
    }

    /** Lets the helper come to a gap after a member, where one way was taken out. */
    private OldVersions helperAtGap(int gone) throws Exception {
        List<RelationMember> members = new ArrayList<>(repaired);
        members.remove(gone);
        helperWithMembers(members, gone - 1);
        h.onFly = true;
        OldVersions old = new OldVersions();
        old.add(1, OLD, repaired);
        old.add(2, NEWER, members);
        h.source = old;
        return old;
    }

    private void walk() throws Exception {
        h.callNextWay(h.currentIndex);
        for (int i = 0; i < 5 && h.question == null && h.gaps == 0; i++) {
            waitForHistory(() -> h.question != null || h.gaps > 0 || h.afterDownload != null);
            Runnable next = h.afterDownload;
            h.afterDownload = null;
            if (next != null) {
                next.run();
            }
        }
    }

    /** The history is loaded on another thread. */
    private static void waitForHistory(BooleanSupplier isReady) throws Exception {
        for (int i = 0; i < 100 && !isReady.getAsBoolean(); i++) {
            Thread.sleep(10);
            SwingUtilities.invokeAndWait(() -> { });
        }
    }

    private static final int SHARED = 72;

    /** Also when the walk comes from further back, and knows in which direction it goes. */
    @Test
    void aGapIsFilledAsItWasBeforeOnTheWay() throws Exception {
        helperAtGap(SHARED);
        h.currentIndex = SHARED - 5;
        walk();
        h.choose(0);

        assertEquals(repaired, route.getMembers());
        assertTrue(h.journal().isFinished());
    }

    @Test
    void aGapIsFilledAsItWasBefore() throws Exception {
        helperAtGap(SHARED);
        walk();
        assertTrue(h.question != null && h.question.contains("as it did before"), h.question);
        assertEquals(1, h.paths.size());
        assertTrue(h.history().label(h.paths.get(0)).contains("as it was until"), h.history().label(h.paths.get(0)));
        h.choose(0);

        assertEquals(repaired, route.getMembers());
        assertTrue(h.journal().isFinished());
    }

    /** The way was deleted and drawn again: another way lies where it was. */
    @Test
    void aWayThatWasDrawnAgainIsFoundByItsOldLine() throws Exception {
        helperAtGap(SHARED);
        Way old = repaired.get(SHARED).getWay();
        List<Node> nodes = old.getNodes();
        Way again = new Way();
        again.setKeys(old.getKeys());
        List<Relation> others = old.referrers(Relation.class).toList();
        others.forEach(r -> r.removeMembersFor(old));
        data.removePrimitive(old);
        again.setNodes(nodes);
        data.addPrimitive(again);
        walk();
        h.choose(0);

        List<RelationMember> expected = new ArrayList<>(repaired);
        expected.set(SHARED, member("", again));
        assertEquals(expected, route.getMembers());
    }

    @Test
    void theMapperCanChooseTheRoadsThatAreThereNow() throws Exception {
        helperAtGap(SHARED);
        walk();
        List<RelationMember> before = route.getMembers();
        h.press('N');

        assertEquals(before, route.getMembers());
        assertNull(h.question);
        assertEquals(1, h.gaps);
    }

    @Test
    void withoutAnAnswerOfTheServerTheHelperGoesOn() throws Exception {
        helperAtGap(SHARED).isBroken = true;
        walk();

        assertNull(h.question);
        assertEquals(1, h.gaps);
        assertTrue(h.journal().text().contains("no answer"), h.journal().text());
    }

    /** Lets the helper come to a gap in a route that was quite different before. */
    private void walkToGapInMovedRoute() throws Exception {
        helperAtGap(SHARED);
        List<RelationMember> other = repaired.subList(SHARED, SHARED + 2);
        OldVersions moved = new OldVersions();
        moved.add(1, OLD, other);
        moved.add(2, NEWER, route.getMembers());
        h.source = moved;
        walk();
        assertNull(h.question);
    }

    private Optional<ChoiceOption> asItWasBefore() {
        return h.choicesOfMode().stream().filter(o -> o.key() == HistoryProposals.KEY).findFirst();
    }

    /** What the route was before is not put first if most of it is different now. */
    @Test
    void anOldVersionOfARouteThatWasMovedIsOnlyAChoice() throws Exception {
        walkToGapInMovedRoute();
        asItWasBefore().orElseThrow().onSelect().run();
        assertTrue(h.question.contains("moved on purpose"), h.question);
        h.choose(0);
        assertEquals(repaired, route.getMembers());
    }

    /** After "Way back" and "Cancel", for instance. */
    @Test
    void theOldVersionIsStillAChoiceWhenTheHelperComesToTheGapAgain() throws Exception {
        walkToGapInMovedRoute();
        assertTrue(asItWasBefore().isPresent());
        h.callNextWay(h.currentIndex);

        assertTrue(asItWasBefore().isPresent());
    }

    @Test
    void theOldVersionIsNoChoiceAtTheNextGap() throws Exception {
        walkToGapInMovedRoute();
        h.history().askAtGap(repaired.get(SHARED + 1).getWay(), null, List.of(), () -> { });

        assertTrue(asItWasBefore().isEmpty());
    }

    @Test
    void theOldVersionIsAskedForWhereNoRoadGoesOn() throws Exception {
        walkToGapInMovedRoute();
        // only old lines of the route go over footways
        Way old = repaired.get(SHARED).getWay();
        old.setKeys(Map.of("highway", "footway"));
        Way last = h.members.get(h.currentIndex).getWay();
        for (Node end : List.of(last.firstNode(), last.lastNode())) {
            end.getParentWays().forEach(w -> h.isWaythere.put(w, 1));
        }
        h.findNextWayAfterDownload(last, last.firstNode(), last.lastNode());
        assertTrue(h.question != null && h.question.contains("moved on purpose"), h.question);
        int index = h.currentIndex;
        h.press('N');
        assertNull(h.question);
        h.findNextWayAfterDownload(last, last.firstNode(), last.lastNode());

        assertTrue(h.currentIndex > index, "the helper goes on");
    }

    @Test
    void anOldWayAgainstAOnewayStreetIsToldWhereTheDirectionsPart() throws Exception {
        for (int gone : new int[] {44, FIRST_THERE + 1, LAST_BACK - 1}) {
            helperAtGap(gone);
            RelationMember old = repaired.get(gone);
            String before = old.getWay().get("oneway");
            old.getWay().put("oneway", "forward".equals(old.getRole()) ? "-1" : "yes");
            old.getWay().put("oneway:bicycle", null);
            h.currentIndex = gone < 50 ? 40 : 80;
            walk();
            assertTrue(h.question.contains("missing in the way"), h.question);
            List<String> labels = h.paths.stream().map(h.history()::label).toList();
            assertTrue(labels.get(labels.size() - 1).contains("against a oneway street"), labels.toString());
            old.getWay().put("oneway", before);
        }
    }

    @Test
    void theOldWayComesFirstWhereTheDirectionsPart() throws Exception {
        for (int gone : new int[] {44, FIRST_THERE + 1, LAST_BACK - 1}) {
            List<RelationMember> members = new ArrayList<>(repaired);
            helperAtGap(gone);
            h.currentIndex = gone < 50 ? 40 : 80;
            walk();
            assertTrue(h.question.contains("missing in the way"), h.question);
            assertTrue(h.history().label(h.paths.get(0)).contains("as it was until"), h.history().label(h.paths.get(0)));
            h.choose(0);
            assertEquals(members, route.getMembers(), "" + gone);
        }
    }

    // ------------------------------------------------------------------ what was filled in behind the helper

    /** The way back is listed in the direction of riding, and the ways that closed its gap have no role yet. */
    private void theGapInTheWayBackIsClosed() throws Exception {
        List<RelationMember> back = new ArrayList<>(repaired.subList(LAST_THERE + 1, LAST_BACK + 1));
        back.set(1, new RelationMember("", back.get(1).getMember()));
        back.set(2, new RelationMember("", back.get(2).getMember()));
        Collections.reverse(back);
        List<RelationMember> members = new ArrayList<>(repaired.subList(0, LAST_THERE + 1));
        members.addAll(back);
        members.addAll(repaired.subList(LAST_BACK + 1, repaired.size()));
        helperWithMembers(members, members.size() - 1);
    }

    @Test
    void atTheEndTheWaysBehindTheHelperGetTheirRolesAndOrder() throws Exception {
        theGapInTheWayBackIsClosed();
        h.deleteExtraWays();

        assertEquals(repaired, route.getMembers());
        assertTrue(h.journal().isFinished());
    }

    @Test
    void waysThatPeopleRideBothWaysKeepNoRole() throws Exception {
        theGapInTheWayBackIsClosed();
        List<RelationMember> before = route.getMembers();
        h.questions().ridesBothWays(List.of(before.get(LAST_THERE + 3).getWay()));
        h.deleteExtraWays();

        assertEquals(before, route.getMembers());
    }

    // ------------------------------------------------------------------ a road that leaves another one halfway

    private static final int BEFORE_LINK = 87;
    private static final long CYCLEWAY_AT_LINK = 1293829263;

    /** The little cycleway to Guido Gezellestraat joins the long one where that is not split. */
    private Way helperBeforeTheLink() throws Exception {
        Way start = repaired.get(BEFORE_LINK + 1).getWay();
        Way whole = way(CYCLEWAY_AT_LINK);
        List<Node> nodes = new ArrayList<>(start.getNodes());
        nodes.addAll(whole.getNodes().subList(1, whole.getNodesCount()));
        List<RelationMember> members = new ArrayList<>(repaired.subList(0, BEFORE_LINK + 1));
        members.addAll(repaired.subList(LAST_BACK + 1, repaired.size()));
        helperWithMembers(members, BEFORE_LINK);
        start.referrers(Relation.class).toList().forEach(r -> r.removeMembersFor(start));
        start.setDeleted(true);
        whole.setNodes(nodes);
        h.callNextWay(BEFORE_LINK);
        assertEquals(1, h.gaps);
        return whole;
    }

    @Test
    void aRoadThatLeavesAnotherOneHalfwayIsProposed() throws Exception {
        Way whole = helperBeforeTheLink();
        chooseTheFirst(() -> h.displayFixVariants(List.of(whole)));

        List<Way> ways = h.members.stream().map(RelationMember::getWay).toList();
        assertEquals(6, ways.get(BEFORE_LINK + 1).getNodesCount(), "only the part up to the little way");
        assertEquals(List.of(repaired.get(LAST_THERE - 1).getWay(), repaired.get(LAST_THERE).getWay()),
            ways.subList(BEFORE_LINK + 2, BEFORE_LINK + 4));
        assertEquals(repaired.get(LAST_BACK + 1).getWay(), ways.get(BEFORE_LINK + 4));
    }

    @Test
    void aRoadThatTheWalkReachesItselfIsNotProposedTwice() throws Exception {
        helperBeforeTheLink();
        List<List<Way>> proposals = h.withWayToNext(List.of(List.of(way(CYCLEWAY_AT_LINK))));
        assertEquals(2, proposals.size());

        assertEquals(List.of(proposals.get(0)), h.withWayToNext(List.of(proposals.get(0))));
        assertEquals(List.of(proposals.get(0).subList(0, 2)), h.withWayToNext(List.of(proposals.get(0).subList(0, 2))));
    }

    /** Chooses the first proposal on the map after something was shown there. */
    private void chooseTheFirst(Runnable show) {
        OsmDataLayer layer = new OsmDataLayer(data, OsmDataLayer.createNewName(), null);
        MainApplication.getLayerManager().addLayer(layer);
        try {
            show.run();
            type('A');
        } finally {
            RoutingHelperChoicePanel.hideFromMap();
            MainApplication.getLayerManager().removeLayer(layer);
        }
    }

    @Test
    void aRoadIsAlsoProposedWhereTheWalkFindsNone() throws Exception {
        helperBeforeTheLink();
        Way last = h.members.get(BEFORE_LINK).getWay();
        for (Node end : List.of(last.firstNode(), last.lastNode())) {
            end.getParentWays().forEach(w -> h.isWaythere.put(w, 1));
        }
        chooseTheFirst(() -> h.findNextWayAfterDownload(last, last.firstNode(), last.lastNode()));

        assertEquals(repaired.get(LAST_THERE).getWay(), h.members.get(BEFORE_LINK + 3).getWay());
    }

    @Test
    void aForbiddenTurnOntoTheNextWayIsNotProposed() throws Exception {
        helperBeforeTheLink();
        Way next = repaired.get(LAST_BACK + 1).getWay();
        Way last = repaired.get(LAST_THERE).getWay();
        assertEquals(last, h.withWayToNext(List.of()).get(0).get(2));
        Node via = WayUtils.entrances(next).stream().filter(last::containsNode).findFirst().orElseThrow();
        Relation restriction = new Relation();
        restriction.put("type", "restriction");
        restriction.put("restriction", "no_left_turn");
        data.addPrimitive(restriction);
        restriction.setMembers(List.of(new RelationMember("from", last), new RelationMember("via", via), new RelationMember("to", next)));

        assertTrue(h.withWayToNext(List.of()).stream().noneMatch(ways -> last.equals(ways.get(ways.size() - 1))));
    }

    @Test
    void aCyclewayComesBeforeAStreetThatIsALittleShorter() {
        DataSet streets = new DataSet();
        Node from = new Node(new LatLon(51, 4));
        Node to = new Node(new LatLon(51, 4.01));
        Node beside = new Node(new LatLon(51.0012, 4.005));
        List.of(from, to, beside).forEach(streets::addPrimitive);
        Way street = new Way();
        street.setNodes(List.of(from, to));
        street.put("highway", "secondary");
        Way cycleway = new Way();
        cycleway.setNodes(List.of(from, beside, to));
        cycleway.put("highway", "cycleway");
        List.of(street, cycleway).forEach(streets::addPrimitive);
        assertTrue(street.getLength() < cycleway.getLength());

        List<List<Piece>> found = new WayBackFinder(route, Set.of(), Set.of(), List.of(to)).find(from, WayBackFinder.PROPOSALS);
        assertEquals(List.of(cycleway, street), found.stream().map(p -> p.get(0).way()).toList());
    }

    /** A street of 70 m, and ways around it: no one rides a kilometre for that. */
    @Test
    void aLongDetourIsNotProposed() {
        for (double away : new double[] {51.0005, 51.005}) {
            DataSet streets = new DataSet();
            List<Node> nodes = List.of(new Node(new LatLon(51, 4)), new Node(new LatLon(51, 4.001)), new Node(new LatLon(away, 4)),
                new Node(new LatLon(away, 4.001)));
            nodes.forEach(streets::addPrimitive);
            Way street = new Way();
            street.setNodes(nodes.subList(0, 2));
            Way around = new Way();
            around.setNodes(List.of(nodes.get(0), nodes.get(2), nodes.get(3), nodes.get(1)));
            for (Way way : List.of(street, around)) {
                way.put("highway", "residential");
                streets.addPrimitive(way);
            }
            boolean isNear = away < 51.001;

            List<List<Piece>> found = new WayBackFinder(route, Set.of(), Set.of(), List.of(nodes.get(1))).find(nodes.get(0), 3);
            assertEquals(isNear ? 2 : 1, found.size());
            List<Piece> only = new WayBackFinder(route, Set.of(street), Set.of(), List.of(nodes.get(1))).find(nodes.get(0), 1).get(0);
            assertEquals(!isNear, WayBackFinder.isDetour(only));
        }
    }

    // ------------------------------------------------------------------ on foot and on a horse

    /** The stretches where the directions part are left alone, and there is nothing to ask. */
    @Test
    void aWalkingRouteThatIsRightStaysAsItIs() throws Exception {
        route.put("route", "hiking");
        helperWithMembers(repaired, 0);
        h.callNextWay(0);

        assertNull(h.question);
        assertEquals(List.of(), h.removal);
        assertEquals(repaired, route.getMembers());
        assertTrue(h.journal().isFinished());
    }

    /** People who walk can go back along a oneway street: there is no need for another way back. */
    @Test
    void onlyAWalkingRouteNeedsNoOtherWayBackAlongAOnewayStreet() throws Exception {
        for (String kind : List.of("hiking", "horse")) {
            route.put("route", kind);
            List<RelationMember> members = new ArrayList<>(repaired.subList(0, FIRST_THERE));
            repaired.subList(FIRST_THERE, LAST_THERE + 1).forEach(m -> members.add(new RelationMember("", m.getMember())));
            members.addAll(repaired.subList(LAST_BACK + 1, repaired.size()));
            helperWithMembers(members, LAST_THERE);
            h.callNextWay(LAST_THERE);

            assertEquals("horse".equals(kind), h.question != null && h.question.contains("no other way back"), kind);
        }
    }

    @Test
    void aGapInAWalkingRouteIsFilledAsItWasBefore() throws Exception {
        route.put("route", "foot");
        helperAtGap(SHARED);
        walk();
        assertTrue(h.question != null && h.question.contains("as it did before"), h.question);
        h.choose(0);

        assertEquals(repaired, route.getMembers());
    }
}
