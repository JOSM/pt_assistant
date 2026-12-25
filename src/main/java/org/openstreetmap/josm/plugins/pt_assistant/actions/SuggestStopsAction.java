// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.GridBagLayout;
import java.awt.event.ActionEvent;
import java.util.List;

import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;

import org.openstreetmap.josm.command.ChangeMembersCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.dialogs.relation.GenericRelationEditor;
import org.openstreetmap.josm.gui.dialogs.relation.actions.AbstractRelationEditorAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorUpdateOn;
import org.openstreetmap.josm.plugins.pt_assistant.data.EndStopRoles;
import org.openstreetmap.josm.plugins.pt_assistant.editor.MissingStops;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile.StopMembers;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.tools.GBC;
import org.openstreetmap.josm.tools.ImageProvider;

/**
 * Relation editor action that adds the stops along the ways that a route does not have yet (#34), each at its place
 * and with the members that the GTFS profile of the route asks for.
 */
public class SuggestStopsAction extends AbstractRelationEditorAction {
    private static final long serialVersionUID = 1L;

    private final transient GenericRelationEditor editor;

    public SuggestStopsAction(IRelationEditorActionAccess editorAccess) {
        super(editorAccess, IRelationEditorUpdateOn.MEMBER_TABLE_SELECTION);
        putValue(SHORT_DESCRIPTION, tr("Add the stops along the ways that the route does not have yet"));
        new ImageProvider("presets/transport", "bus").getResource().attachImageIcon(this, true);
        editor = (GenericRelationEditor) editorAccess.getEditor();
        updateEnabledState();
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        Relation route = editor.getRelation();
        if (route == null || route.getDataSet() == null) {
            return;
        }
        StopMembers style = GtfsOperatorProfile.stopMembersOf(route);
        JCheckBox bothSides = new JCheckBox(tr("Also on the side of the road where one does not get on"),
            !MissingStops.isOneSided(route));
        JSpinner distance = new JSpinner(new SpinnerNumberModel(MissingStops.DEFAULT_METRES, 5.0, 200.0, 5.0));
        JPanel panel = new JPanel(new GridBagLayout());
        panel.add(new JLabel(describe(style)), GBC.eol().insets(0, 0, 0, 6));
        panel.add(new JLabel(tr("Max distance (m):")), GBC.std());
        panel.add(distance, GBC.eol().insets(6, 0, 0, 4));
        panel.add(bothSides, GBC.eol());
        int choice = JOptionPane.showConfirmDialog(MainApplication.getMainFrame(), panel, tr("Add missing stops"),
            JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (choice != JOptionPane.OK_OPTION) {
            return;
        }

        editor.apply();
        MissingStops.Result found = MissingStops.of(route, style, bothSides.isSelected(),
            ((Number) distance.getValue()).doubleValue());
        if (!found.added().isEmpty()) {
            List<RelationMember> members = EndStopRoles.afterChange(route, found.members(),
                GtfsOperatorProfile.wantsEndStopRoles());
            UndoRedoHandler.getInstance().add(new ChangeMembersCommand(route, members));
            editor.reloadDataFromRelation();
            List<OsmPrimitive> added = found.added().stream().map(RelationMember::getMember).toList();
            route.getDataSet().setSelected(added);
            // the editor loads the members again after a change, and forgets which ones were selected
            SwingUtilities.invokeLater(() -> editorAccess.getMemberTableModel().setSelectedMembers(
                route.getMembers().stream().filter(m -> added.contains(m.getMember())).toList()));
        }
        new Notification(message(found)).setIcon(JOptionPane.INFORMATION_MESSAGE).show();
    }

    private static String describe(StopMembers style) {
        return switch (style) {
            case PLATFORMS -> tr("The GTFS profile for this route asks for platforms only.");
            case STOP_POSITIONS -> tr("The GTFS profile for this route asks for stop positions only.");
            case BOTH -> tr("The GTFS profile for this route asks for each stop position followed by its platform.");
        };
    }

    /**
     * Returns what to tell the user about the stops that were found.
     * @param found what was found
     * @return one or two sentences
     */
    public static String message(MissingStops.Result found) {
        int added = found.added().size();
        String text = added == 0 ? tr("No additional stops found along the route")
            : trn("Added {0} stop member. It is selected.", "Added {0} stop members. They are selected.", added, added);
        if (found.unclear() == 0) {
            return text;
        }
        return text + " " + trn("{0} stop was left out: the direction of travel past it is not known, as the ways there are not connected.",
            "{0} stops were left out: the direction of travel past them is not known, as the ways there are not connected.",
            found.unclear(), found.unclear());
    }

    @Override
    protected void updateEnabledState() {
        setEnabled(editor != null && RouteUtils.isPTRoute(editor.getRelation()));
    }
}
