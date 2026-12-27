// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.ActionEvent;
import java.lang.reflect.Proxy;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.gui.dialogs.relation.actions.AbstractRelationEditorAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.gui.tagging.TagEditorModel;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;

@BasicPreferences
class EditorTagsTest {
    private final TagEditorModel tags = new TagEditorModel();
    private final IRelationEditorActionAccess access = (IRelationEditorActionAccess) Proxy.newProxyInstance(
        EditorTagsTest.class.getClassLoader(), new Class<?>[] {IRelationEditorActionAccess.class},
        (proxy, method, args) -> "getTagModel".equals(method.getName()) ? tags : null);

    private Relation route() {
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        tags.initFromPrimitive(route);
        return route;
    }

    @Test
    void theTagsOfTheEditorAreThoseThatWereTyped() {
        Relation route = route();
        assertFalse(RouteUtils.isVersionTwoPTRoute(EditorTags.of(access)));
        tags.add("public_transport:version", "2");
        assertTrue(RouteUtils.isVersionTwoPTRoute(EditorTags.of(access)));
        assertFalse(route.hasKey("public_transport:version"));
    }

    @Test
    void anActionIsUpdatedForEachChange() {
        route();
        int[] updates = {0};
        new AbstractRelationEditorAction(access, EditorTags.EACH_CHANGE) {
            private static final long serialVersionUID = 1L;

            @Override
            protected void updateEnabledState() {
                updates[0]++;
            }

            @Override
            public void actionPerformed(ActionEvent e) {
                // only the updates matter
            }
        };
        tags.add("operator", "De Lijn");
        int first = updates[0];
        assertTrue(first > 0);
        tags.add("public_transport:version", "2");
        assertTrue(updates[0] > first);
    }

    @Test
    void aRouteIsWaitedForOnlyOnce() {
        route();
        int before = tags.getTableModelListeners().length;
        StopsBesideWaysTab.addTo(access);
        assertEquals(before + 1, tags.getTableModelListeners().length);
        tags.add("operator", "De Lijn");
        assertEquals(before + 1, tags.getTableModelListeners().length);
        tags.add("public_transport:version", "2");
        assertEquals(before, tags.getTableModelListeners().length);
    }
}
