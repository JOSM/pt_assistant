// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import javax.swing.SwingUtilities;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.dialogs.relation.RelationDialogManager;
import org.openstreetmap.josm.gui.dialogs.relation.RelationEditor;
import org.openstreetmap.josm.gui.dialogs.relation.RelationEditorHooks;
import org.openstreetmap.josm.gui.dialogs.relation.actions.AbstractRelationEditorAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionGroup;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.actions.RoutingAction;
import org.openstreetmap.josm.plugins.pt_assistant.gui.PTAssistantLayerManager;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Main;
import org.openstreetmap.josm.testutils.annotations.Projection;
import org.openstreetmap.josm.testutils.mockers.WindowMocker;

/** Tests that the fix for a wrong stretch without a repair opens the relation editor and starts the routing helper. */
@BasicPreferences
@Main
@Projection
class FixStartsHelperTest {
    private final DataSet ds = new DataSet();
    private OsmDataLayer layer;
    /** What was selected each time the helper was started: it begins there. */
    private final List<List<OsmPrimitive>> starts = new ArrayList<>();
    /** The parts of the editor that was opened last. */
    private IRelationEditorActionAccess opened;
    private boolean testing = true;

    private Node node(double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(Node... nodes) {
        Way way = new Way();
        way.setNodes(List.of(nodes));
        way.put("highway", "primary");
        ds.addPrimitive(way);
        return way;
    }

    private RelationMember stop(Node at, String name) {
        at.put("public_transport", "stop_position");
        at.put("bus", "yes");
        at.put("name", name);
        return new RelationMember("stop", at);
    }

    /**
     * Makes a route of four ways; there is no road between the second and the third. It is in the ocean, as JOSM looks
     * for the region of what is selected, and tests may have loaded only a part of what it needs for that.
     */
    private Relation route(double lat) {
        Node a = node(lat, -30);
        Node b = node(lat, -30.002);
        Node c = node(lat, -30.004);
        Node d = node(lat, -30.01);
        Node e = node(lat, -30.012);
        Node f = node(lat, -30.014);
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        route.setMembers(List.of(stop(a, "A" + lat), stop(c, "C" + lat), stop(e, "E" + lat), stop(f, "F" + lat),
            new RelationMember("", way(a, b)), new RelationMember("", way(b, c)), new RelationMember("", way(d, e)),
            new RelationMember("", way(e, f))));
        ds.addPrimitive(route);
        return route;
    }

    private final class Started extends RoutingAction {
        private static final long serialVersionUID = 1L;

        Started(IRelationEditorActionAccess access) {
            super(access);
            opened = access;
        }

        @Override
        public void actionPerformed(java.awt.event.ActionEvent e) {
            starts.add(List.copyOf(ds.getSelected()));
        }
    }

    @BeforeEach
    void setUp() {
        SegmentChecker.reset();
        layer = new OsmDataLayer(ds, "test", null);
        MainApplication.getLayerManager().addLayer(layer);
        new WindowMocker(); // the relation editor is a window, and there is no screen
        // the map is not on a screen, so the layer needs something else to draw on
        PTAssistantLayerManager.PTLM.getLayer().paint(new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB).createGraphics(),
            MainApplication.getMap().mapView, null);
        RelationEditorHooks.addActionsToMembers(new IRelationEditorActionGroup() {
            @Override
            public int order() {
                return 1;
            }

            @Override
            public List<AbstractRelationEditorAction> getActions(IRelationEditorActionAccess access) {
                return testing ? List.of(new Started(access)) : List.of(); // a group cannot be taken away again
            }
        });
    }

    @AfterEach
    void closeEditors() {
        testing = false;
        // the windows are not real ones, so they cannot be closed with their layer
        RelationDialogManager editors = RelationDialogManager.getRelationDialogManager();
        for (Relation route : ds.getRelations()) {
            RelationEditor editor = editors.getEditorForRelation(layer, route);
            if (editor != null) {
                editors.windowClosed(new WindowEvent(editor, WindowEvent.WINDOW_CLOSED));
            }
        }
    }

    /** Fixes the wrong stretches of all routes as JOSM does, and returns their warnings when they are back on the list. */
    private List<TestError> fix(Runnable otherFix) throws Exception {
        PTAssistantValidatorTest validator = new PTAssistantValidatorTest();
        validator.startTest(null);
        ds.getRelations().forEach(validator::visit);
        validator.endTest();
        List<TestError> errors = validator.getErrors().stream()
            .filter(error -> error.getCode() == PTAssistantValidatorTest.ERROR_CODE_STOP_BY_STOP).toList();
        assertEquals(ds.getRelations().size(), errors.size(), validator.getErrors().toString());
        layer.validationErrors.addAll(errors);
        MainApplication.worker.submit(() -> {
            for (TestError error : errors) {
                assertTrue(error.isFixable());
                assertNull(error.getFix(), "the fix itself changes nothing");
                error.setIgnored(true);
            }
            otherFix.run();
            Thread.sleep(3L * FixDisplay.DELAY_MS); // another fix that takes long
            assertEquals(List.of(), starts, "not while JOSM is still fixing");
            SwingUtilities.invokeAndWait(layer.validationErrors::clear);
            return null;
        }).get();
        for (int i = 0; i < 50 && layer.validationErrors.isEmpty(); i++) {
            Thread.sleep(100);
            SwingUtilities.invokeAndWait(() -> { });
        }
        SwingUtilities.invokeAndWait(() -> { });
        assertTrue(errors.stream().noneMatch(TestError::isIgnored));
        assertEquals(Set.copyOf(errors), Set.copyOf(layer.validationErrors));
        return errors;
    }

    @Test
    void theHelperStartsAtTheWaysOfTheWrongStretch() throws Exception {
        Relation route = route(51);
        // another warning of the route is fixed too: its way is not a part of the stretch
        fix(() -> FixDisplay.show(route, List.of(route.getMember(7).getMember())));
        assertEquals(1, starts.size());
        assertEquals(Set.of(route.getMember(5).getMember(), route.getMember(6).getMember()), Set.copyOf(starts.get(0)));
        assertEquals(starts.get(0), opened.getMemberTableModel().getSelectedMembers().stream().map(RelationMember::getMember).toList());
    }

    @Test
    void theHelperDoesNotStartForSeveralRoutes() throws Exception {
        route(51);
        route(52);
        fix(() -> { });
        assertEquals(List.of(), starts);
    }

    @Test
    void theHelperDoesNotStartIfTheEditorHasUnappliedChanges() throws Exception {
        Relation route = route(51);
        SwingUtilities.invokeAndWait(() -> {
            FixDisplay.openEditor(layer, route, Set.of());
            opened.getMemberTableModel().remove(0);
        });
        fix(() -> { });
        assertEquals(List.of(), starts);
        assertEquals(7, opened.getMemberTableModel().getRowCount());
    }
}
