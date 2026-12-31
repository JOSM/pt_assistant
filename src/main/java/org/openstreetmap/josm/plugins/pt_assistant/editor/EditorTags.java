// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import java.util.function.Predicate;

import javax.swing.SwingUtilities;
import javax.swing.event.TableModelEvent;
import javax.swing.event.TableModelListener;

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
     * Does something once for an editor that is being made, if its tags are of the right kind, or else as soon as they
     * are. The editor and its table with tags are ready with the change by then.
     *
     * @param access the editor
     * @param kind tells whether the tags are of the right kind
     * @param action what to do
     */
    static void once(IRelationEditorActionAccess access, Predicate<Relation> kind, Runnable action) {
        if (kind.test(of(access))) {
            // the editor makes its tabs after its buttons
            SwingUtilities.invokeLater(action);
            return;
        }
        access.getTagModel().addTableModelListener(new TableModelListener() {
            @Override
            public void tableChanged(TableModelEvent e) {
                if (kind.test(of(access))) {
                    access.getTagModel().removeTableModelListener(this);
                    // the table with the tags first has to be ready with this change
                    SwingUtilities.invokeLater(action);
                }
            }
        });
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
