// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorUpdateOn;

/** The tags as they are in a relation editor, which are not in the relation before they are applied. */
public final class EditorTags {

    /**
     * Updates an action each time a tag is changed. {@link IRelationEditorUpdateOn#TAG_CHANGE} only does that for the
     * first change after the tags were loaded or applied.
     */
    public static final IRelationEditorUpdateOn EACH_CHANGE =
        (access, action) -> access.getTagModel().addTableModelListener(action);

    private EditorTags() {
        // only static methods
    }

    /**
     * Returns the tags that are in the editor now.
     *
     * @param access the editor
     * @return a relation that is not in the data and has these tags, but no members
     */
    public static Relation of(IRelationEditorActionAccess access) {
        Relation tagged = new Relation();
        access.getTagModel().applyToPrimitive(tagged);
        return tagged;
    }
}
