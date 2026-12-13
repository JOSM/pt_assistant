// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.event.ActionEvent;

import javax.swing.ImageIcon;

import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.gui.dialogs.relation.IRelationEditor;
import org.openstreetmap.josm.gui.dialogs.relation.actions.AbstractRelationEditorAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorUpdateOn;
import org.openstreetmap.josm.tools.ImageProvider;

/**
 * Relation editor button: opens the PT route editor for a route, or the line diagram for a route_master. Pending
 * changes in JOSM's editor are applied first; members that are not loaded are downloaded first.
 */
public final class OpenPtEditorAction extends AbstractRelationEditorAction {
    private static final long serialVersionUID = 1L;

    public OpenPtEditorAction(IRelationEditorActionAccess editorAccess) {
        super(editorAccess, IRelationEditorUpdateOn.TAG_CHANGE);
        putValue(NAME, tr("PT editor"));
        ImageIcon icon = ImageProvider.getIfAvailable("dialogs", "relationlist");
        if (icon != null) {
            putValue(SMALL_ICON, new ImageProvider("dialogs", "relationlist").setSize(ImageProvider.ImageSizes.SMALLICON).get());
        }
        updateEnabledState();
    }

    private Relation relation() {
        IRelationEditor editor = getEditor();
        return editor == null ? null : editor.getRelation();
    }

    private static boolean isRouteMaster(Relation r) {
        return r != null && r.hasTag("type", "route_master");
    }

    @Override
    protected void updateEnabledState() {
        Relation r = relation();
        boolean enabled = r != null && r.getDataSet() != null && (PtRouteEditorDialog.canOpen(r) || isRouteMaster(r));
        setEnabled(enabled);
        putValue(SHORT_DESCRIPTION, isRouteMaster(r)
            ? tr("Show the routes of this line as a schematic diagram")
            : tr("Open the PT route editor: stops next to the ways they are on"));
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        Relation r = relation();
        if (r == null) {
            return;
        }
        if (getEditor().isDirtyRelation()) {
            if (getEditor() instanceof org.openstreetmap.josm.gui.dialogs.relation.GenericRelationEditor generic) {
                generic.apply();
            }
        }
        // members that are not loaded are downloaded first
        MemberLoader.open(java.util.List.of(r));
    }
}
