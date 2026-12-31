// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.KeyEvent;
import java.awt.event.KeyListener;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
        private boolean paused;
        private boolean onMap;

        Helper() {
            super(null);
        }

        @Override
        void ask(String text, List<Way> white, List<List<Piece>> offered, List<String> labels, IntConsumer onChoice,
                List<ChoiceOption> others) {
            assertEquals(offered.size(), labels.size());
            if (onMap) {
                super.ask(text, white, offered, labels, onChoice, others);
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
            memberTableModel.applyToRelation(relation);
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
        }

        @Override
        void findNextWayBeforeDownload(Way way, Node node) {
            ended++;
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

        assertTrue(h.question.startsWith("People cannot ride back along"), h.question);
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

        assertTrue(h.question.startsWith("People cannot ride back along"), h.question);
        h.press(ESCAPE);
        assertTrue(h.paused);
        assertEquals(before, route.getMembers());
        assertEquals(before, h.members);
    }

    @Test
    void theMapperIsNotAskedAgain() {
        h.callNextWay(LAST_THERE);
        h.press('N');
        assertEquals(1, h.ended);
        h.callNextWay(h.currentIndex);
        assertEquals(2, h.ended);
    }

    @Test
    void aOnewayThatPeopleRideBothWaysIsNoReasonForAWayBack() {
        Way odd = way(ODD_CYCLEWAY);
        odd.put("oneway", "yes");
        int at = h.members.stream().map(RelationMember::getMember).toList().indexOf(odd);
        h.currentIndex = at;
        h.callNextWay(at);
        assertTrue(h.question.contains("ride back along"), h.question);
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
    void roadsAreDownloadedWhereTheyMayBeMissing() throws Exception {
        h.onFly = true;
        RoutingHelperHarness.set(data, "dataSources", new java.util.concurrent.CopyOnWriteArrayList<>());
        h.callNextWay(LAST_THERE);
        h.press(WayBack.KEY);

        assertFalse(h.downloaded.isEmpty());
        assertEquals(new HashSet<>(h.downloaded).size(), h.downloaded.size());
        for (int i = 0; i < 20 && h.question == null; i++) {
            h.afterDownload.run();
        }
        assertEquals("Which way do people ride back?", h.question);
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

    @Test
    void aWayThatIsOnlyTakenForAPartIsSplit() throws Exception {
        // the last way there and the street after it are one way, and people ride back through it for a part
        Relation loop = new Relation();
        loop.put("type", "route");
        loop.put("route", "bicycle");
        DataSet ds = new DataSet();
        Node a = node(ds, 50, 4);
        Node b = node(ds, 50, 4.001);
        Node c = node(ds, 50, 4.002);
        Node d = node(ds, 50, 4.003);
        Node side = node(ds, 50.0005, 4.002);
        Node e = node(ds, 50, 4.004);
        Way first = way(ds, a, b, c);
        Way oneway = way(ds, c, d);
        oneway.put("oneway", "yes");
        Way last = way(ds, d, e);
        Way around = way(ds, d, side, b);
        List.of(first, oneway, last).forEach(w -> loop.addMember(new RelationMember("", w)));
        ds.addPrimitive(loop);
        data = ds;
        route = loop;
        helper();
        h.currentIndex = 1;
        UndoRedoHandler.CommandQueueListener editor = (undo, redo) -> h.memberTableModel.populate(route);
        UndoRedoHandler.getInstance().addCommandQueueListener(editor);
        try {
            h.callNextWay(1);
            h.press(WayBack.KEY);
            assertEquals(1, h.paths.size());
            h.choose(0);
        } finally {
            UndoRedoHandler.getInstance().removeCommandQueueListener(editor);
        }

        List<RelationMember> now = route.getMembers();
        assertEquals(List.of(List.of(a, b), List.of(b, c), List.of(c, d), List.of(d, side, b), List.of(d, e)),
            now.stream().map(m -> m.getWay().getNodes()).toList());
        assertEquals(List.of("", "forward", "forward", "forward", ""), now.stream().map(RelationMember::getRole).toList());
        assertEquals(around, now.get(3).getWay());
        assertEquals(now, h.members);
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
}
