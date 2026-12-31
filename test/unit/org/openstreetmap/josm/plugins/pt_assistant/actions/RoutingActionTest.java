// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.gui.dialogs.relation.GenericRelationEditor;
import org.openstreetmap.josm.gui.dialogs.relation.RelationEditor;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.PublicTransportMendRelationAction;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;

/** The button of the routing helper in the relation editor. */
@BasicPreferences
class RoutingActionTest {
    private static final List<String> LOG = new ArrayList<>();

    private static class Helper extends PublicTransportMendRelationAction {
        private String name;

        Helper() {
            super(null);
        }

        @Override
        public void initialise() {
            LOG.add(name + " starts");
        }

        @Override
        public void stop() {
            LOG.add(name + " stops");
        }
    }

    private static class Button extends RoutingAction {
        Button() {
            super(null);
        }

        @Override
        void callAction() {
            LOG.add("called");
        }
    }

    /** Makes an object without its constructor, as a relation editor cannot be made without a screen. */
    private static <T> T make(Class<T> type) throws ReflectiveOperationException {
        Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        return type.cast(((sun.misc.Unsafe) f.get(null)).allocateInstance(type));
    }

    private static Helper helper(String name) throws ReflectiveOperationException {
        Helper helper = make(Helper.class);
        helper.name = name;
        return helper;
    }

    @Test
    void aSecondClickStopsTheHelperBefore() throws ReflectiveOperationException {
        LOG.clear();
        Button button = make(Button.class);
        button.start(helper("first"));
        button.start(helper("second"));
        assertEquals(List.of("first starts", "first stops", "second starts"), LOG);
    }

    /** Applying a closed editor, which has no relation any more, would add a copy of the route. */
    @Test
    void aHelperIsNotStartedWhenTheEditorWasClosedDuringTheDownload() throws ReflectiveOperationException {
        LOG.clear();
        Button button = make(Button.class);
        button.editor = make(GenericRelationEditor.class);
        button.startIfOpen();
        assertEquals(List.of(), LOG);
        Field relation = RelationEditor.class.getDeclaredField("relation");
        relation.setAccessible(true);
        relation.set(button.editor, new Relation());
        button.startIfOpen();
        assertEquals(List.of("called"), LOG);
    }
}
