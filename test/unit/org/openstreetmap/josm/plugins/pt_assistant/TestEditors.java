// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant;

import java.lang.reflect.Field;
import java.util.Collection;
import java.util.List;

import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Tag;
import org.openstreetmap.josm.gui.dialogs.relation.MemberTableModel;
import org.openstreetmap.josm.gui.tagging.presets.TaggingPresetHandler;

/** Parts of a relation editor for tests, as the editor itself cannot be made without a screen. */
public final class TestEditors {
    private TestEditors() {
        // only static methods
    }

    /** Makes an object without its constructor: its fields are not set, not even those with a value of their own. */
    public static <T> T withoutConstructor(Class<T> type) throws ReflectiveOperationException {
        Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        return type.cast(((sun.misc.Unsafe) f.get(null)).allocateInstance(type));
    }

    /** Returns the member list of an editor of this relation, still empty. */
    public static MemberTableModel memberTable(Relation relation) {
        return new MemberTableModel(relation, null, new TaggingPresetHandler() {
            @Override
            public Collection<OsmPrimitive> getSelection() {
                return List.of(relation);
            }

            @Override
            public void updateTags(List<Tag> tags) {
                // only the members are changed
            }
        });
    }
}
