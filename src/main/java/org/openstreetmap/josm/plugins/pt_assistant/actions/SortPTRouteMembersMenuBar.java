// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.event.ActionEvent;
import java.util.Collection;

import javax.swing.JOptionPane;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/**
 * Sorts the members of a PT route. It orders first the ways, then the stops
 * according to the assigned ways
 *
 * @author giacomo
 *
 */
public class SortPTRouteMembersMenuBar extends JosmAction {

    /**
     * Creates a new SortPTRouteMembersAction
     */
    public SortPTRouteMembersMenuBar() {
        super(tr("Sort PT Route Members"), "icons/sortptroutemembers", tr("Sort PT Route Members"), null, true);
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        for (Relation rel : getLayerManager().getEditDataSet().getSelectedRelations()) {
            if (!SortPTRouteMembersAction.collectIncompletePrimitives(rel).isEmpty()) {
                if (JOptionPane.YES_OPTION == JOptionPane.showOptionDialog(MainApplication.getMainFrame(),
                        tr("The relation has incomplete members. Do you want to download them and continue with the sorting?"),
                        tr("Incomplete Members"), JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE,
                        null, null, null)) {
                    SortPTRouteMembersAction.downloadIncompleteAndContinue(rel, () -> continueAfterDownload(rel));
                } else {
                    return;
                }
            } else {
                continueAfterDownload(rel);
            }
        }
    }

    private void continueAfterDownload(Relation rel) {
        Relation newRel = new Relation(rel);
        SortPTRouteMembersAction.sortPTRouteMembers(newRel);
        if (!newRel.getMembers().equals(rel.getMembers()) || !newRel.getKeys().equals(rel.getKeys())) {
            UndoRedoHandler.getInstance().add(new ChangeCommand(rel, newRel));
        }
    }

    @Override
    protected void updateEnabledState() {
        super.updateEnabledState();
        updateEnabledStateOnCurrentSelection();
    }

    @Override
    protected void updateEnabledState(final Collection<? extends OsmPrimitive> selection) {
        setEnabled(
            selection != null &&
            !selection.isEmpty() &&
            selection.stream().allMatch(it -> it instanceof Relation r && RouteUtils.isVersionTwoPTRoute(r))
        );
    }
}
