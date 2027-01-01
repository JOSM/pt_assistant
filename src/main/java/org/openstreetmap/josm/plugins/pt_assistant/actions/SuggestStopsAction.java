// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.GridBagLayout;
import java.awt.event.ActionEvent;
import java.util.List;
import java.util.stream.IntStream;

import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.command.ChangeMembersCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.DataSet;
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
 * and with the members that the user chooses.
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
        addStops(editor.getRelation(), editorAccess);
    }

    /**
     * Asks which stops to add, and adds them.
     * @param route the route
     * @param access the editor that is open on the route, or null
     */
    private static void addStops(Relation route, IRelationEditorActionAccess access) {
        if (route == null || route.getDataSet() == null) {
            return;
        }
        // the editor can have members that were not applied yet
        List<RelationMember> present = access == null ? route.getMembers()
            : IntStream.range(0, access.getMemberTableModel().getRowCount()).mapToObj(access.getMemberTableModel()::getValue).toList();
        List<StopMembers> styles = List.of(StopMembers.values());
        JComboBox<String> style = new JComboBox<>(styles.stream().map(StopMembers::label).toArray(String[]::new));
        style.setSelectedIndex(styles.indexOf(MissingStops.styleFor(route, present)));
        style.setToolTipText(tr("A route with few or no platforms gets only stop positions. For the others, "
            + "and for a bus route without stops, the GTFS profile says what to add."));
        JCheckBox bothSides = new JCheckBox(tr("Also on the side of the road where one does not get on"),
            !MissingStops.isOneSided(route));
        JSpinner distance = new JSpinner(new SpinnerNumberModel(MissingStops.DEFAULT_METRES, 5.0, 200.0, 5.0));
        JPanel panel = new JPanel(new GridBagLayout());
        panel.add(new JLabel(tr("Stops to add:")), GBC.std());
        panel.add(style, GBC.eol().insets(6, 0, 0, 4));
        panel.add(new JLabel(tr("Max distance (m):")), GBC.std());
        panel.add(distance, GBC.eol().insets(6, 0, 0, 4));
        panel.add(bothSides, GBC.eol());
        int choice = JOptionPane.showConfirmDialog(MainApplication.getMainFrame(), panel, tr("Add missing stops"),
            JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (choice != JOptionPane.OK_OPTION) {
            return;
        }

        GenericRelationEditor editor = access == null ? null : (GenericRelationEditor) access.getEditor();
        if (editor != null) {
            editor.apply();
        }
        MissingStops.Result found = MissingStops.of(route, styles.get(style.getSelectedIndex()), bothSides.isSelected(),
            ((Number) distance.getValue()).doubleValue());
        if (!found.added().isEmpty()) {
            List<RelationMember> members = EndStopRoles.afterChange(route, found.members(),
                GtfsOperatorProfile.wantsEndStopRoles());
            UndoRedoHandler.getInstance().add(new ChangeMembersCommand(route, members));
            List<OsmPrimitive> added = found.added().stream().map(RelationMember::getMember).toList();
            route.getDataSet().setSelected(added);
            if (editor != null) {
                editor.reloadDataFromRelation();
                // the editor loads the members again after a change, and forgets which ones were selected
                SwingUtilities.invokeLater(() -> access.getMemberTableModel().setSelectedMembers(
                    route.getMembers().stream().filter(m -> added.contains(m.getMember())).toList()));
            }
        }
        new Notification(message(found)).setIcon(JOptionPane.INFORMATION_MESSAGE).show();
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

    /** The same in the menu, for the selected route or the one that is open in a relation editor. */
    public static class MenuAction extends JosmAction {
        private static final long serialVersionUID = 1L;

        public MenuAction() {
            super(tr("Add missing stops"), "presets/transport/bus",
                tr("Add the stops along the ways that the route does not have yet"), null, true, "pt_assistant/add-missing-stops", false);
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            DataSet ds = getLayerManager().getEditDataSet();
            List<IRelationEditorActionAccess> editors = OpenRelationEditors.ofRoutes(ds);
            List<Relation> routes = ds.getSelectedRelations().stream().filter(RouteUtils::isPTRoute).toList();
            if (routes.isEmpty()) {
                routes = editors.stream().map(access -> access.getEditor().getRelation()).distinct().toList();
            }
            if (routes.size() != 1) {
                new Notification(tr("Select one route of public transport, or open it in the relation editor."))
                    .setIcon(JOptionPane.INFORMATION_MESSAGE).show();
                return;
            }
            Relation route = routes.get(0);
            addStops(route, editors.stream().filter(access -> route.equals(access.getEditor().getRelation())).findFirst().orElse(null));
        }

        @Override
        protected void updateEnabledState() {
            setEnabled(getLayerManager().getEditDataSet() != null);
        }
    }
}
