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
    /** What was selected each time the helper was started: it begins there. */
    private final List<List<OsmPrimitive>> starts = new ArrayList<>();

    private Node node(double lon) {
        Node n = new Node(new LatLon(51, lon));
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

    private final class Started extends RoutingAction {
        private static final long serialVersionUID = 1L;
        Started(IRelationEditorActionAccess access) {
            super(access);
        }

        @Override
        public void actionPerformed(java.awt.event.ActionEvent e) {
            starts.add(List.copyOf(ds.getSelected()));
        }
    }

    @Test
    void theHelperStartsAtTheWaysOfTheWrongStretch() throws Exception {
        Node a = node(4);
        Node b = node(4.002);
        Node c = node(4.004);
        Node d = node(4.01);
        Node e = node(4.012);
        Node f = node(4.014);
        Way ab = way(a, b);
        Way bc = way(b, c);
        Way de = way(d, e); // there is no road from c to d
        Way ef = way(e, f);
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        route.setMembers(List.of(stop(a, "A"), stop(c, "C"), stop(e, "E"), stop(f, "F"), new RelationMember("", ab),
            new RelationMember("", bc), new RelationMember("", de), new RelationMember("", ef)));
        ds.addPrimitive(route);
        MainApplication.getLayerManager().addLayer(new OsmDataLayer(ds, "test", null));
        new WindowMocker(); // the relation editor is a window, and there is no screen
        // the map is not on a screen, so the layer needs something else to draw on
        PTAssistantLayerManager.PTLM.getLayer().paint(new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB).createGraphics(),
            MainApplication.getMap().mapView, null);
        boolean[] testing = {true}; // a group cannot be taken away again
        RelationEditorHooks.addActionsToMembers(new IRelationEditorActionGroup() {
            @Override
            public int order() {
                return 1;
            }

            @Override
            public List<AbstractRelationEditorAction> getActions(IRelationEditorActionAccess access) {
                return testing[0] ? List.of(new Started(access)) : List.of();
            }
        });
        try {
            PTAssistantValidatorTest validator = new PTAssistantValidatorTest();
            validator.startTest(null);
            validator.visit(route);
            validator.endTest();
            List<TestError> errors = validator.getErrors().stream()
                .filter(error -> error.getCode() == PTAssistantValidatorTest.ERROR_CODE_STOP_BY_STOP).toList();
            assertEquals(1, errors.size(), validator.getErrors().toString());
            assertTrue(validator.isFixable(errors.get(0)));

            assertNull(validator.fixError(errors.get(0)), "the fix itself changes nothing");
            for (int i = 0; i < 50 && starts.isEmpty(); i++) {
                Thread.sleep(100);
                SwingUtilities.invokeAndWait(() -> { });
            }
            assertEquals(1, starts.size());
            assertEquals(Set.of(bc, de), Set.copyOf(starts.get(0)));
        } finally {
            testing[0] = false;
            // the window is not a real one, so it cannot be closed with its layer
            RelationDialogManager editors = RelationDialogManager.getRelationDialogManager();
            RelationEditor editor = editors.getEditorForRelation(FixDisplay.layerOf(route), route);
            if (editor != null) {
                editors.windowClosed(new WindowEvent(editor, WindowEvent.WINDOW_CLOSED));
            }
        }
    }
}
