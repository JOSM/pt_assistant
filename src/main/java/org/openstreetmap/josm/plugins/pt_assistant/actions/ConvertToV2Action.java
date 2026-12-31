// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.Component;
import java.awt.GridBagLayout;
import java.awt.event.ActionEvent;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import javax.swing.JCheckBox;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextArea;

import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.DefaultNameFormatter;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.dialogs.relation.GenericRelationEditor;
import org.openstreetmap.josm.gui.dialogs.relation.MemberTableModel;
import org.openstreetmap.josm.gui.dialogs.relation.RelationDialogManager;
import org.openstreetmap.josm.gui.dialogs.relation.RelationEditor;
import org.openstreetmap.josm.gui.dialogs.relation.actions.AbstractRelationEditorAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorUpdateOn;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.data.BothDirections;
import org.openstreetmap.josm.plugins.pt_assistant.data.EndStopRoles;
import org.openstreetmap.josm.plugins.pt_assistant.data.PtV2Conversion;
import org.openstreetmap.josm.plugins.pt_assistant.data.RoundTrip;
import org.openstreetmap.josm.plugins.pt_assistant.editor.EditorButton;
import org.openstreetmap.josm.plugins.pt_assistant.editor.EditorTags;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.plugins.pt_assistant.utils.DialogUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.wizard.WizardDialog;
import org.openstreetmap.josm.tools.GBC;
import org.openstreetmap.josm.tools.ImageProvider;

/**
 * Relation editor button: makes a PTv2 route of an older one, after asking in one window what to do. It also splits a
 * route that is tagged as PTv2, but still has the stops of both directions.
 */
public final class ConvertToV2Action extends AbstractRelationEditorAction implements EditorButton.Placed {
    private static final long serialVersionUID = 1L;

    /**
     * Creates the button.
     *
     * @param editorAccess the editor
     */
    public ConvertToV2Action(IRelationEditorActionAccess editorAccess) {
        super(editorAccess, EditorTags.EACH_CHANGE, IRelationEditorUpdateOn.MEMBER_TABLE_CHANGE);
        putValue(NAME, tr("Convert to PTv2"));
        putValue(SHORT_DESCRIPTION, tr("Convert this route to version 2 of the public transport schema"));
        new ImageProvider("dialogs/relation", "convert_to_v2.svg").getResource().attachImageIcon(this, true);
        updateEnabledState();
    }

    /**
     * Returns whether a route is one to convert.
     *
     * @param route a relation
     * @return true for a public transport route that is not PTv2, or that has the stops of both directions
     */
    public static boolean canConvert(Relation route) {
        return RouteUtils.isPTRoute(route)
            && (!route.hasTag("public_transport:version", "2") || BothDirections.of(route).isPresent());
    }

    @Override
    protected void updateEnabledState() {
        if (getEditor() == null || getEditor().getRelation() == null) {
            setEnabled(false);
            return;
        }
        Relation edited = EditorTags.of(editorAccess);
        MemberTableModel members = editorAccess.getMemberTableModel();
        if (members != null) {
            edited.setMembers(IntStream.range(0, members.getRowCount()).mapToObj(members::getValue).toList());
        }
        setEnabled(canConvert(edited));
    }

    @Override
    public EditorButton place() {
        return EditorButton.RELATION;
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
        BothDirections both = BothDirections.of(route).map(BothDirections::withMissingRoads).orElse(null);
        RoundTrip trip = both == null ? RoundTrip.of(route).orElse(null) : null;
        if (trip != null) {
            convert(editor, route, trip);
            return;
        }
        Questions questions = new Questions(route, PtV2Conversion.routeMasterOf(route), both);
        if (!isConfirmed(editor, questions)) {
            return;
        }
        PtV2Conversion conversion = new PtV2Conversion(route, r -> {
            if (questions.removeOneways.isSelected()) {
                RouteUtils.removeOnewayAndSplitRoundaboutWays(r);
                RouteUtils.addWayMembersAdjacentToPlatforms(r);
            }
        });
        conversion.flip(questions.flipRoute.isSelected(), questions.flipOpposite.isSelected());
        conversion.split(questions.opposite.isSelected(), questions.routeMaster.isSelected(), r -> {
            if (conversion.getBySide() == null) {
                SortPTRouteMembersAction.sortPTRouteMembers(r);
            }
            assignEndStopRoles(r);
        });
        carryOut(editor, route, conversion, questions.routeMaster.isSelected());
    }

    /** Converts a route that is one trip there and back. Its ways and stops are in order, so nothing is sorted. */
    private static void convert(GenericRelationEditor editor, Relation route, RoundTrip trip) {
        RoundTripQuestions questions = new RoundTripQuestions(route, trip);
        if (!isConfirmed(editor, questions)) {
            return;
        }
        PtV2Conversion conversion = new PtV2Conversion(route, r -> { });
        if (questions.split.isSelected()) {
            conversion.split(trip, questions.turn(), questions.routeMaster.isSelected(), ConvertToV2Action::assignEndStopRoles);
        } else {
            conversion.keep(trip, ConvertToV2Action::assignEndStopRoles);
        }
        carryOut(editor, route, conversion, questions.routeMaster.isSelected());
    }

    private static boolean isConfirmed(GenericRelationEditor editor, JPanel questions) {
        Object[] buttons = {tr("Convert"), tr("Cancel")};
        return JOptionPane.showOptionDialog(editor, questions, tr("Convert to PTv2"), JOptionPane.DEFAULT_OPTION,
            JOptionPane.PLAIN_MESSAGE, null, buttons, buttons[0]) == 0;
    }

    private static void assignEndStopRoles(Relation route) {
        if (GtfsOperatorProfile.wantsEndStopRoles().test(route)) {
            route.setMembers(EndStopRoles.assign(route.getMembers()));
        }
    }

    private static void carryOut(GenericRelationEditor editor, Relation route, PtV2Conversion conversion, boolean withMaster) {
        UndoRedoHandler.getInstance().add(conversion.command());
        editor.reloadDataFromRelation();
        if (conversion.getOpposite() != null) {
            if (withMaster) {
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
        final JCheckBox flipRoute = new JCheckBox(tr("Swap from and to of this route, also in its name and note"));
        final JCheckBox flipOpposite = new JCheckBox(tr("Swap from and to of the new route, also in its name and note"));
        private final transient Relation route;
        private JTextArea routeTags;
        private JTextArea oppositeTags;
        /** Not asked if the directions are told apart by the side of the road: that finds these ways itself. */
        final JCheckBox removeOneways = new JCheckBox(tr("Remove oneway streets and parts of roundabouts"));

        /**
         * Creates the questions.
         *
         * @param route the route
         * @param present the route_master the route is in; null if there is none
         * @param both the directions, if only the side of the road tells them apart; else null
         */
        Questions(Relation route, Relation present, BothDirections both) {
            super(new GridBagLayout());
            this.route = route;
            boolean canFlip = !PtV2Conversion.flipped(route).isEmpty();
            // with another route in the route_master, the opposite direction is probably there already
            opposite.setSelected(both != null || present == null || present.getMembersCount() < 2);
            routeMaster.setText(routeMasterText(route, present));
            routeMaster.setSelected(true);
            flipOpposite.setSelected(canFlip);
            if (both == null) {
                text(tr("The route gets the tag public_transport:version=2, and its ways and stops are sorted. "
                    + "Stops with a role for the opposite direction, such as backward_stop, are taken out."), 0);
            } else {
                describe(both);
                if (canFlip) {
                    add(flipRoute, GBC.eol().insets(0, 6, 0, 0));
                    routeTags = text(tagsOf(route), 22);
                }
            }
            add(opposite, GBC.eol().insets(0, 6, 0, 0));
            text(tr("It gets the stops that are taken out."), 22);
            if (canFlip) {
                add(flipOpposite, GBC.eol().insets(22, 2, 0, 0));
                oppositeTags = text(tagsOf(route), 44);
            }
            add(routeMaster, GBC.eol().insets(22, 2, 0, 0));
            for (JCheckBox box : List.of(opposite, flipRoute, flipOpposite)) {
                box.addActionListener(e -> update());
            }
            update();
            if (both != null) {
                return;
            }
            add(removeOneways, GBC.eol().insets(0, 8, 0, 0));
            text(tr("This helps if the route has the ways of both directions. The ways next to the stops stay. "
                + "A GPX layer keeps what the route was. The routing helper can then add the missing ways again."), 22);
        }

        /** Returns what happens to the route_master if the route becomes two. */
        static String routeMasterText(Relation route, Relation present) {
            Relation ofLine = present == null ? PtV2Conversion.routeMasterOfLine(route) : null;
            if (present != null) {
                return tr("Add the new route to the route_master");
            }
            return ofLine == null ? tr("Put both routes in a new route_master")
                : tr("Add both routes to the route_master \"{0}\" ({1})", name(ofLine),
                    trn("{0} route", "{0} routes", ofLine.getMembersCount(), ofLine.getMembersCount()));
        }

        private void describe(BothDirections both) {
            text(tr("This route has the stops of both directions. The side of the road that they are on tells which "
                + "ones are for the way back."), 0);
            text(tr("The route gets the tag public_transport:version=2, and keeps the stops and ways from {0} to {1}.",
                name(both.ends().get(0)), name(both.ends().get(1))), 0);
            List<OsmPrimitive> inBoth = both.inBoth().stream().filter(p -> !both.ends().contains(p)).toList();
            if (!inBoth.isEmpty()) {
                text(tr("These stops stay in both directions; please check them: {0}",
                    inBoth.stream().map(Questions::name).distinct().collect(Collectors.joining(", "))), 0);
            }
        }

        static String name(OsmPrimitive stop) {
            return stop.hasKey("name") ? stop.get("name") : stop.getDisplayName(DefaultNameFormatter.getInstance());
        }

        private void update() {
            routeMaster.setEnabled(opposite.isSelected());
            flipOpposite.setEnabled(opposite.isSelected());
            Relation shown = new Relation(route);
            if (flipRoute.isSelected()) {
                PtV2Conversion.flipped(route).forEach(shown::put);
            }
            show(routeTags, shown);
            if (flipOpposite.isSelected()) {
                PtV2Conversion.flipped(shown).forEach(shown::put);
            }
            show(oppositeTags, shown);
        }

        private static void show(JTextArea area, Relation route) {
            if (area != null) {
                area.setText(tagsOf(route));
            }
        }

        /** Returns the tags of a route that can change, one on each line. */
        static String tagsOf(Relation route) {
            return Stream.of("from", "to", "via", "name", "note").filter(route::hasKey).map(key -> key + "=" + route.get(key))
                .collect(Collectors.joining("\n"));
        }

        private JTextArea text(String text, int indent) {
            return addText(this, text, indent);
        }

        /** Adds a text that is as high as it has to be. */
        static JTextArea addText(JPanel panel, String text, int indent) {
            JTextArea area = WizardDialog.text(text);
            area.setColumns(40);
            // a text area only knows its height at the width it has
            area.setSize(480 - indent, Short.MAX_VALUE);
            area.setPreferredSize(area.getPreferredSize());
            panel.add(area, GBC.eol().fill(GBC.HORIZONTAL).insets(indent, 0, 0, 0));
            return area;
        }
    }
}
