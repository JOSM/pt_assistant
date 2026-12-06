// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.GridBagLayout;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import javax.swing.ButtonGroup;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;

import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.dialogs.relation.GenericRelationEditor;
import org.openstreetmap.josm.gui.dialogs.relation.actions.AbstractRelationEditorAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorUpdateOn;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopToWaySideLookup;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopToWaySideLookup.SideFilter;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopToWaySideLookup.StopWayAssociation;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.tools.GBC;
import org.openstreetmap.josm.tools.ImageProvider;
import org.openstreetmap.josm.tools.RightAndLefthandTraffic;

/**
 * Relation editor action that suggests nearby stops/platforms in route traversal order (#34).
 */
public class SuggestStopsAction extends AbstractRelationEditorAction {
    private final GenericRelationEditor editor;

    public SuggestStopsAction(IRelationEditorActionAccess editorAccess) {
        super(editorAccess, IRelationEditorUpdateOn.MEMBER_TABLE_SELECTION);
        putValue(SHORT_DESCRIPTION, tr("Suggest stops along the route ways"));
        new ImageProvider("presets/transport", "bus").getResource().attachImageIcon(this, true);
        editor = (GenericRelationEditor) editorAccess.getEditor();
        updateEnabledState();
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        Relation rel = editor.getRelation();
        if (rel == null || rel.getDataSet() == null) {
            return;
        }
        editor.apply();

        SideFilter defaultSide = inferDefaultSide(rel);
        JRadioButton rightBtn = new JRadioButton(tr("Right side of road"), defaultSide == SideFilter.RIGHT);
        JRadioButton leftBtn = new JRadioButton(tr("Left side of road"), defaultSide == SideFilter.LEFT);
        JRadioButton bothBtn = new JRadioButton(tr("Both sides"), defaultSide == SideFilter.BOTH);
        ButtonGroup group = new ButtonGroup();
        group.add(rightBtn);
        group.add(leftBtn);
        group.add(bothBtn);

        JSpinner distanceSpinner = new JSpinner(new SpinnerNumberModel(35.0, 5.0, 200.0, 5.0));
        JCheckBox preferStopArea = new JCheckBox(tr("Prefer stop_area pairings"), true);

        JPanel panel = new JPanel(new GridBagLayout());
        panel.add(new JLabel(tr("Suggest stops on:")), GBC.eol());
        panel.add(rightBtn, GBC.eol().insets(10, 2, 0, 0));
        panel.add(leftBtn, GBC.eol().insets(10, 2, 0, 0));
        panel.add(bothBtn, GBC.eol().insets(10, 2, 0, 6));
        panel.add(new JLabel(tr("Max distance (m):")), GBC.std());
        panel.add(distanceSpinner, GBC.eol().insets(6, 0, 0, 4));
        panel.add(preferStopArea, GBC.eol().insets(0, 4, 0, 0));

        int choice = JOptionPane.showConfirmDialog(
            MainApplication.getMainFrame(),
            panel,
            tr("Suggest Stops"),
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE
        );
        if (choice != JOptionPane.OK_OPTION) {
            return;
        }

        SideFilter filter = rightBtn.isSelected()
            ? SideFilter.RIGHT
            : (leftBtn.isSelected() ? SideFilter.LEFT : SideFilter.BOTH);
        double maxDist = ((Number) distanceSpinner.getValue()).doubleValue();

        List<RelationMember> suggested = suggestStopMembers(
            rel,
            rel.getDataSet(),
            filter,
            maxDist,
            preferStopArea.isSelected()
        );
        if (suggested.isEmpty()) {
            new Notification(tr("No additional stops found along the route"))
                .setIcon(JOptionPane.INFORMATION_MESSAGE)
                .show();
            return;
        }

        Relation newRel = new Relation(rel);
        int insertIdx = 0;
        List<RelationMember> members = new ArrayList<>(newRel.getMembers());
        while (insertIdx < members.size() && PTStop.isPTStop(members.get(insertIdx))) {
            insertIdx++;
        }
        members.addAll(insertIdx, suggested);
        newRel.setMembers(members);
        UndoRedoHandler.getInstance().add(new ChangeCommand(rel, newRel));
        editor.reloadDataFromRelation();

        new Notification(trn("Added {0} suggested stop member", "Added {0} suggested stop members", suggested.size(), suggested.size()))
            .setIcon(JOptionPane.INFORMATION_MESSAGE)
            .show();
    }

    /**
     * Suggests stop/platform {@link RelationMember}s along the ordered ways of {@code route}.
     */
    public static List<RelationMember> suggestStopMembers(
        Relation route,
        DataSet ds,
        SideFilter sideFilter,
        double maxDistanceMeters,
        boolean preferStopArea
    ) {
        if (route == null || ds == null) {
            return List.of();
        }
        List<Way> orderedWays = collectOrderedWays(route);
        if (orderedWays.isEmpty()) {
            return List.of();
        }

        Set<OsmPrimitive> alreadyInRoute = new LinkedHashSet<>();
        for (RelationMember rm : route.getMembers()) {
            if (rm.getMember() != null) {
                alreadyInRoute.add(rm.getMember());
            }
        }

        StopToWaySideLookup lookup = new StopToWaySideLookup(ds, maxDistanceMeters);
        List<OsmPrimitive> dsStops = collectCandidateStops(ds);
        List<RelationMember> suggestions = new ArrayList<>();
        Set<OsmPrimitive> alreadySuggested = new LinkedHashSet<>(alreadyInRoute);

        for (int i = 0; i < orderedWays.size(); i++) {
            Way way = orderedWays.get(i);
            Way prev = i > 0 ? orderedWays.get(i - 1) : null;
            Way next = i + 1 < orderedWays.size() ? orderedWays.get(i + 1) : null;
            boolean forward = isWayTraversedForward(way, prev, next);

            List<StopWayAssociation> matches = new ArrayList<>();
            for (OsmPrimitive stop : dsStops) {
                if (alreadySuggested.contains(stop)) {
                    continue;
                }
                Optional<StopWayAssociation> assoc = lookup.evaluateStopOnDirectedWay(stop, way, forward);
                if (assoc.isPresent() && sideFilter.matches(assoc.get().side())) {
                    matches.add(assoc.get());
                }
            }
            matches.sort(
                java.util.Comparator.comparingDouble(StopWayAssociation::positionAlongWay)
                    .thenComparingDouble(StopWayAssociation::distanceMeters)
            );

            for (StopWayAssociation match : matches) {
                OsmPrimitive stop = match.stop();
                if (alreadySuggested.contains(stop)) {
                    continue;
                }
                if (preferStopArea) {
                    addStopAreaMembersIfPresent(stop, way, alreadySuggested, suggestions);
                }
                if (!alreadySuggested.contains(stop)) {
                    alreadySuggested.add(stop);
                    String role = PTStop.isPTStopPosition(new RelationMember("stop", stop)) && stop instanceof Node
                        && way.containsNode((Node) stop)
                        ? "stop"
                        : "platform";
                    suggestions.add(new RelationMember(role, stop));
                }
            }
        }
        return List.copyOf(suggestions);
    }

    private static void addStopAreaMembersIfPresent(
        OsmPrimitive stop,
        Way servingWay,
        Set<OsmPrimitive> seen,
        List<RelationMember> out
    ) {
        for (OsmPrimitive ref : stop.getReferrers()) {
            if (ref instanceof Relation area && StopUtils.isStopArea(area)) {
                for (RelationMember rm : area.getMembers()) {
                    OsmPrimitive m = rm.getMember();
                    if (m instanceof Node n && StopUtils.isStopPosition(n) && servingWay.containsNode(n) && seen.add(n)) {
                        out.add(new RelationMember("stop", n));
                    }
                }
            }
        }
    }

    private static List<Way> collectOrderedWays(Relation route) {
        List<Way> ways = new ArrayList<>();
        collectOrderedWays(route, new LinkedHashSet<>(), ways);
        return ways;
    }

    private static void collectOrderedWays(Relation rel, Set<Relation> visited, List<Way> out) {
        if (rel == null || rel.isIncomplete() || !visited.add(rel)) {
            return;
        }
        for (RelationMember rm : rel.getMembers()) {
            if (RouteUtils.isRouteWayMember(rm) && rm.getWay() != null && !rm.getWay().isIncomplete()) {
                out.add(rm.getWay());
            } else if (rm.isRelation() && !PTStop.isPTStop(rm) && rm.getRelation() != null) {
                collectOrderedWays(rm.getRelation(), visited, out);
            }
        }
    }

    static boolean isWayTraversedForward(Way way, Way prev, Way next) {
        if (way.getNodesCount() < 2) {
            return true;
        }
        Node first = way.firstNode();
        Node last = way.lastNode();
        if (prev != null && prev.getNodesCount() >= 2) {
            if (first.equals(prev.firstNode()) || first.equals(prev.lastNode())) {
                return true;
            }
            if (last.equals(prev.firstNode()) || last.equals(prev.lastNode())) {
                return false;
            }
        }
        if (next != null && next.getNodesCount() >= 2) {
            if (last.equals(next.firstNode()) || last.equals(next.lastNode())) {
                return true;
            }
            if (first.equals(next.firstNode()) || first.equals(next.lastNode())) {
                return false;
            }
        }
        return true;
    }

    private static List<OsmPrimitive> collectCandidateStops(DataSet ds) {
        List<OsmPrimitive> stops = new ArrayList<>();
        for (Node n : ds.getNodes()) {
            if (StopToWaySideLookup.isCandidateStop(n)) {
                stops.add(n);
            }
        }
        for (Way w : ds.getWays()) {
            if (StopToWaySideLookup.isCandidateStop(w)) {
                stops.add(w);
            }
        }
        return stops;
    }

    private static SideFilter inferDefaultSide(Relation rel) {
        if (rel.hasTag("route", "tram", "train", "rail", "light_rail", "subway")) {
            return SideFilter.BOTH;
        }
        for (Way w : collectOrderedWays(rel)) {
            if (w.getNodesCount() > 0 && w.firstNode().isLatLonKnown()) {
                LatLon ll = w.firstNode().getCoor();
                return RightAndLefthandTraffic.isRightHandTraffic(ll) ? SideFilter.RIGHT : SideFilter.LEFT;
            }
        }
        return SideFilter.RIGHT;
    }

    @Override
    protected void updateEnabledState() {
        setEnabled(editor != null && RouteUtils.isPTRoute(editor.getRelation()));
    }
}
