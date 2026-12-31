// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.KeyEvent;
import java.awt.event.KeyListener;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import java.util.stream.IntStream;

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
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionTypeCalculator;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.TestEditors;
import org.openstreetmap.josm.plugins.pt_assistant.TestFiles;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.WayBackFinder.Piece;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Step;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel.ChoiceOption;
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
            gaps++;
            ended++;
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

        assertTrue(h.question.contains("no other way to ride back"), h.question);
        h.press(WayBack.KEY);
        assertEquals("Which way do people ride back?", h.question);
        assertEquals(List.of(true, false), h.paths.stream().map(p -> uses(p, way(BACK_STREET))).toList(),
            "along IJzerenwegstraat, or back through Guido Gezellestraat");
        for (List<Piece> path : h.paths) {
            assertTrue(h.members.get(LAST_THERE + 1).getWay().containsNode(path.get(0).from()));
            for (Piece piece : path) {
                List<Node> nodes = piece.way().getNodes();
                boolean forward = nodes.indexOf(piece.from()) < nodes.indexOf(piece.to());
                assertFalse(ThereAndBack.isAgainstOneway(new Step(piece.way(), forward ? nodes.get(0) : nodes.get(nodes.size() - 1))),
                    "against the oneway direction of " + piece.way());
            }
        }
    }

    @Test
    void theChosenWayBackGetsItsRolesAndPlaces() {
        h.callNextWay(LAST_THERE);
        h.press(WayBack.KEY);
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
            type(WayBack.KEY);
            assertEquals("Which way do people ride back?", h.question);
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
        h.press(WayBack.KEY);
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
        h.press(WayBack.KEY);
        h.press('M');
        h.choose(0);
        h.press('Q');
        h.press(ESCAPE);

        assertTrue(h.question.contains("no other way to ride back"), h.question);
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
        assertTrue(h.question.contains("no other way to ride back"), h.question);
        h.press('K');

        h.currentIndex = LAST_THERE;
        h.callNextWay(LAST_THERE);
        h.press(WayBack.KEY);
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
        h.callNextWay(LAST_THERE);
        h.press(WayBack.KEY);

        assertNull(h.question, "it downloads first");
        assertTrue(h.downloaded.contains(nodes.get(0)), "at the end of the missing street");
        street.setNodes(nodes);
        data.addPrimitive(street);
        for (int i = 0; i < 20 && h.question == null; i++) {
            h.afterDownload.run();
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
            h.press(WayBack.KEY);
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
            h.press(WayBack.KEY);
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
            h.press(WayBack.KEY);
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
        h.press(WayBack.KEY);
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
        assertTrue(h.actions.get(1).label().contains("along them"), "both oneway streets");
        h.press(WayBack.KEY);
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
        h.press(WayBack.KEY);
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
        assertTrue(h.question.contains("no other way to ride back"), h.question);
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
        assertTrue(h.question.startsWith("People can only ride back along"), h.question);
        assertEquals(List.of(), h.removal);
        h.choose(0);
        assertEquals(repaired.subList(86, 91), route.getMembers().subList(86, 91), "Stationsplein and Guido Gezellestraat");
        assertEquals(List.of("backward", "forward", "forward", "forward", "forward", "forward"), roles().subList(91, 97));
        assertEquals(List.of(), problems().stream().filter(p -> p > 82 && p < 97).toList());

        // the street behind the station goes on in one direction, and there is still the odd cycleway
        assertTrue(h.question.startsWith("The route ends here"), h.question);
        h.press('N');
        assertTrue(h.question.contains("no other way to ride back"), h.question);
        assertEquals(way(ODD_CYCLEWAY), h.currentWay);
        assertFalse(h.journal().isFinished());
        h.press('N');
        assertTrue(h.journal().isFinished());
    }

    @Test
    void theWayBackIsNotInTheRouteTwice() throws Exception {
        // the way back lies between two ways that join
        Way around = way(small, d, side);
        Way around2 = way(small, side, b);
        helperOn(small, 2, way(small, a, b), way(small, b, c), oneway(small, c, d), way(small, d, e),
            around2, around, way(small, e, node(small, 50, 4.005)));
        // what the sorter would do at once is left to the mapper here
        h.sorted().add(new HashSet<>(List.of(around, around2, h.members.get(1).getWay(), h.members.get(2).getWay())));
        h.callNextWay(2);
        h.press(WayBack.KEY);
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
        assertTrue(h.question.startsWith("People can only ride back along"), h.question);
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
}
