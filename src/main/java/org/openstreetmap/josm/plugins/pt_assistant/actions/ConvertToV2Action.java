// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.Component;
import java.awt.GridBagLayout;
import java.awt.event.ActionEvent;

import javax.swing.JCheckBox;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextArea;

import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.dialogs.relation.GenericRelationEditor;
import org.openstreetmap.josm.gui.dialogs.relation.RelationDialogManager;
import org.openstreetmap.josm.gui.dialogs.relation.RelationEditor;
import org.openstreetmap.josm.gui.dialogs.relation.actions.AbstractRelationEditorAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.data.EndStopRoles;
import org.openstreetmap.josm.plugins.pt_assistant.data.PtV2Conversion;
import org.openstreetmap.josm.plugins.pt_assistant.editor.EditorTags;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.plugins.pt_assistant.utils.DialogUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.wizard.WizardDialog;
import org.openstreetmap.josm.tools.GBC;
import org.openstreetmap.josm.tools.ImageProvider;

/** Relation editor button: makes a PTv2 route of an older one, after asking in one window what to do. */
public final class ConvertToV2Action extends AbstractRelationEditorAction {
    private static final long serialVersionUID = 1L;

    /**
     * Creates the button.
     *
     * @param editorAccess the editor
     */
    public ConvertToV2Action(IRelationEditorActionAccess editorAccess) {
        super(editorAccess, EditorTags.EACH_CHANGE);
        putValue(NAME, tr("Convert to PTv2"));
        putValue(SHORT_DESCRIPTION, tr("Convert this route to version 2 of the public transport schema"));
        new ImageProvider("dialogs/relation", "convert_to_v2.svg").getResource().attachImageIcon(this, true);
        updateEnabledState();
    }

    /**
     * Returns whether a route is one to convert.
     *
     * @param route a relation
     * @return true for a public transport route that is not PTv2
     */
    public static boolean canConvert(Relation route) {
        return RouteUtils.isPTRoute(route) && !route.hasTag("public_transport:version", "2");
    }

    @Override
    protected void updateEnabledState() {
        setEnabled(getEditor() != null && getEditor().getRelation() != null && canConvert(EditorTags.of(editorAccess)));
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        GenericRelationEditor editor = (GenericRelationEditor) getEditor();
        editor.apply();
        Relation route = editor.getRelation();
        if (route == null || route.getDataSet() == null || !canConvert(route)) {
            return;
        }
        if (SortPTRouteMembersAction.collectIncompletePrimitives(route).isEmpty()) {
            convert(editor, route);
        } else if (DialogUtils.showYesNoQuestion((Component) editor, tr("Not all members are downloaded"),
                tr("The relation has incomplete members.\nDo you want to download them and continue with the conversion?"))) {
            SortPTRouteMembersAction.downloadIncompleteAndContinue(route, () -> convert(editor, route));
        }
    }

    private static void convert(GenericRelationEditor editor, Relation route) {
        Questions questions = new Questions(PtV2Conversion.routeMasterOf(route));
        Object[] buttons = {tr("Convert"), tr("Cancel")};
        if (JOptionPane.showOptionDialog(editor, questions, tr("Convert to PTv2"), JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, buttons, buttons[0]) != 0) {
            return;
        }
        PtV2Conversion conversion = new PtV2Conversion(route, r -> {
            if (questions.removeOneways.isSelected()) {
                RouteUtils.removeOnewayAndSplitRoundaboutWays(r);
                RouteUtils.addWayMembersAdjacentToPlatforms(r);
            }
        });
        conversion.split(questions.opposite.isSelected(), questions.routeMaster.isSelected(), r -> {
            SortPTRouteMembersAction.sortOnTheRightSide(r);
            if (GtfsOperatorProfile.wantsEndStopRoles().test(r)) {
                r.setMembers(EndStopRoles.assign(r.getMembers()));
            }
        });
        UndoRedoHandler.getInstance().add(conversion.command());
        editor.reloadDataFromRelation();
        if (conversion.getOpposite() != null) {
            if (questions.routeMaster.isSelected()) {
                open(PtV2Conversion.routeMasterOf(route)).toBack();
            }
            open(conversion.getOpposite());
        }
    }

    private static RelationEditor open(Relation relation) {
        OsmDataLayer layer = MainApplication.getLayerManager().getEditLayer();
        RelationEditor editor = RelationDialogManager.getRelationDialogManager().getEditorForRelation(layer, relation);
        if (editor == null) {
            editor = RelationEditor.getEditor(layer, relation, null);
            editor.setVisible(true);
        } else {
            editor.reloadDataFromRelation();
        }
        return editor;
    }

    /** What to do besides the conversion itself. */
    static final class Questions extends JPanel {
        private static final long serialVersionUID = 1L;
        final JCheckBox opposite = new JCheckBox(tr("Make a route for the opposite direction"));
        final JCheckBox routeMaster = new JCheckBox();
        final JCheckBox removeOneways = new JCheckBox(tr("Remove oneway streets and parts of roundabouts"));

        /**
         * Creates the questions.
         *
         * @param present the route_master the route is in; null if there is none
         */
        Questions(Relation present) {
            super(new GridBagLayout());
            // with another route in the route_master, the opposite direction is probably there already
            opposite.setSelected(present == null || present.getMembersCount() < 2);
            routeMaster.setText(present == null ? tr("Put both routes in a new route_master")
                : tr("Add the new route to the route_master"));
            routeMaster.setSelected(true);
            opposite.addActionListener(e -> update());
            update();
            text(tr("The route gets the tag public_transport:version=2, and its ways and stops are sorted. "
                + "Stops with a role for the opposite direction, such as backward_stop, are taken out."), 0);
            add(opposite, GBC.eol().insets(0, 6, 0, 0));
            text(tr("It gets the stops that are taken out, and from and to change places."), 22);
            add(routeMaster, GBC.eol().insets(22, 2, 0, 0));
            add(removeOneways, GBC.eol().insets(0, 8, 0, 0));
            text(tr("This helps if the route has the ways of both directions. The ways next to the stops stay. "
                + "A GPX layer keeps what the route was. The routing helper can then add the missing ways again."), 22);
        }

        private void update() {
            routeMaster.setEnabled(opposite.isSelected());
        }

        private void text(String text, int indent) {
            JTextArea area = WizardDialog.text(text);
            area.setColumns(40);
            // a text area only knows its height at the width it has
            area.setSize(480 - indent, Short.MAX_VALUE);
            area.setPreferredSize(area.getPreferredSize());
            add(area, GBC.eol().fill(GBC.HORIZONTAL).insets(indent, 0, 0, 0));
        }
    }
}
