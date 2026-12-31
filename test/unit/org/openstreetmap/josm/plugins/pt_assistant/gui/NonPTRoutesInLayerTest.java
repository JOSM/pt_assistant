// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.beans.PropertyChangeEvent;
import java.lang.reflect.Field;
import java.util.List;
import java.util.function.Function;

import javax.swing.SwingUtilities;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.dialogs.relation.GenericRelationEditor;
import org.openstreetmap.josm.gui.dialogs.relation.RelationEditor;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.TestEditors;
import org.openstreetmap.josm.plugins.pt_assistant.gui.NonPTRoutesInLayer.Choice;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Main;
import org.openstreetmap.josm.testutils.annotations.Projection;

/** Tests when the mapper is asked whether the layer shows bicycle, foot and horse routes, and what the answer does. */
@BasicPreferences
@Main
@Projection
class NonPTRoutesInLayerTest {

    private final Function<Component, Choice> original = NonPTRoutesInLayer.question;
    private final PTAssistantLayerManager manager = PTAssistantLayerManager.PTLM;
    private final DataSet data = new DataSet();
    private Relation bicycle;
    private Relation bus;
    private int asked;

    @BeforeEach
    void start() {
        forget();
        bicycle = route("bicycle");
        bus = route("bus");
        bus.put("public_transport:version", "2");
        MainApplication.getLayerManager().addLayer(new OsmDataLayer(data, "test", null));
        data.addSelectionListener(manager);
    }

    @AfterEach
    void stop() {
        data.removeSelectionListener(manager);
        NonPTRoutesInLayer.question = original;
        forget();
    }

    private static void forget() {
        PTProperties.INCLUDE_NON_PT_ROUTES.put(false);
        NonPTRoutesInLayer.choose(Choice.HIDE);
        NonPTRoutesInLayer.choose(Choice.ASK);
    }

    private Relation route(String mode) {
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", mode);
        data.addPrimitive(route);
        return route;
    }

    private void answer(Choice answer, boolean always) {
        NonPTRoutesInLayer.question = parent -> {
            asked++;
            return RememberedQuestion.answered(NonPTRoutesInLayer.SETTING, answer, always);
        };
    }

    private void select(Relation... routes) throws Exception {
        SwingUtilities.invokeAndWait(() -> data.setSelected(routes));
        SwingUtilities.invokeAndWait(() -> { /* the question comes after the selection */ });
    }

    private boolean isShown(Relation route) {
        return MainApplication.getLayerManager().containsLayer(manager.getLayer()) && manager.getLayer().shows(route);
    }

    @Test
    void theRouteIsShownAfterYesAndTheMapperIsAskedOnce() throws Exception {
        answer(Choice.SHOW, false);
        select(bicycle);
        assertTrue(isShown(bicycle));
        select();
        select(route("hiking"));
        assertEquals(1, asked);
        assertEquals(Choice.ASK, NonPTRoutesInLayer.setting(), "without the tick box it is only for now");
    }

    @Test
    void theAnswerIsKeptWithTheTickBox() throws Exception {
        answer(Choice.HIDE, true);
        select(bicycle);
        assertFalse(isShown(bicycle));
        assertEquals(Choice.HIDE, NonPTRoutesInLayer.setting());
        NonPTRoutesInLayer.choose(Choice.ASK);
        select();
        select(bicycle);
        assertEquals(2, asked, "the preferences can bring the question back");
    }

    @Test
    void aClosedWindowMeansNotNow() throws Exception {
        answer(null, true);
        select(bicycle);
        select();
        select(bicycle);
        assertEquals(1, asked);
        assertFalse(isShown(bicycle));
        assertEquals(Choice.ASK, NonPTRoutesInLayer.setting());
    }

    @Test
    void aBusRouteNeedsNoQuestionAndIsShownWhateverTheAnswer() throws Exception {
        answer(Choice.HIDE, false);
        select(bus);
        assertEquals(0, asked);
        assertTrue(isShown(bus));
        select(bus, bicycle);
        assertEquals(1, asked);
        assertEquals(List.of(true, false), List.of(isShown(bus), isShown(bicycle)));
    }

    @Test
    void whoLetTheValidatorIncludeTheseRoutesIsNotAsked() throws Exception {
        PTProperties.INCLUDE_NON_PT_ROUTES.put(true);
        answer(Choice.HIDE, false);
        select(bicycle);
        assertEquals(0, asked);
        assertTrue(isShown(bicycle));
    }

    @Test
    void theRelationEditorAsksAsWell() throws Exception {
        GenericRelationEditor editor = TestEditors.withoutConstructor(GenericRelationEditor.class);
        Field relation = RelationEditor.class.getDeclaredField("relation");
        relation.setAccessible(true);
        relation.set(editor, bicycle);
        answer(Choice.SHOW, false);
        SwingUtilities.invokeAndWait(() -> manager.propertyChange(new PropertyChangeEvent(this, "focusedWindow", null, editor)));
        SwingUtilities.invokeAndWait(() -> { /* the question comes after the change of focus */ });
        assertEquals(1, asked);
        assertTrue(isShown(bicycle));
    }
}
