// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trc;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JToolBar;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;

import org.openstreetmap.josm.actions.AutoScaleAction;
import org.openstreetmap.josm.command.ChangeMembersCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.DataSelectionListener;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.event.DataSetListenerAdapter;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.dialogs.relation.RelationEditor;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.util.HighlightHelper;
import org.openstreetmap.josm.plugins.pt_assistant.actions.SuggestStopsAction;
import org.openstreetmap.josm.plugins.pt_assistant.data.EndStopRoles;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.plugins.pt_assistant.gui.DirectionLook;
import org.openstreetmap.josm.plugins.pt_assistant.network.LineInfo;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.plugins.pt_assistant.network.StopVisit;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.plugins.pt_assistant.network.TripWay;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.LineBadges;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbBridge;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.TransportNameFormat;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.StopWayFetcher;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.tools.Logging;

/**
 * A window showing one route relation as its stops next to its ways, travelled bottom to top, with basic edits that
 * keep the members in PTv2 order.
 */
public final class PtRouteEditorDialog extends JDialog {
    private static final long serialVersionUID = 1L;

    private static final Map<Relation, PtRouteEditorDialog> OPEN = new HashMap<>();

    private final Relation relation;
    private final DataSet dataSet;
    private final RouteStripPanel stripPanel = new RouteStripPanel();
    private final JScrollPane scroll = new JScrollPane(stripPanel);
    private final JLabel title = new JLabel();
    private final JPanel lineBadges = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 0));
    private final JLabel notice = new JLabel();
    private final DefaultListModel<StopVisit> unplacedModel = new DefaultListModel<>();
    private final JList<StopVisit> unplacedList = new JList<>(unplacedModel);
    private final JPanel unplacedPanel = new JPanel(new BorderLayout());
    private final JCheckBox leftHand = new JCheckBox(tr("Left-hand traffic"));
    private final AbstractAction findStopWays = action(tr("Find their ways"),
        tr("Download the ways within {0} m of these stops and add the way each stop lies on to the route, next to "
            + "the way of the route it joins (or at the end)", (int) StopWayFetcher.RADIUS_METRES),
        this::findWaysForUnplacedStops);
    private final javax.swing.JTextArea unplacedInfo = new javax.swing.JTextArea(2, 40);
    private final AbstractAction addStopWay = action(tr("Add its way"),
        tr("Add the way the selected stop lies on to the route, at the place described"), this::addWayOfSelectedStop);
    private final AbstractAction downloadNearStop = action(tr("Download ways near it"),
        tr("Download the ways within {0} m of the selected stop, to find the way it lies on",
            (int) StopWayFetcher.RADIUS_METRES), this::downloadNearSelectedStop);
    /** The way found for the selected unplaced stop in the loaded data, or null. */
    private Way selectedStopWay;
    /** Set while the list is filled again after a change: the selection then does not move the map. */
    private boolean refillingUnplaced;
    /** After "Add its way": the member index of that stop; the next unplaced stop is selected on the next rebuild. */
    private int selectAfterMember = -1;
    /** What the last search did for each stop, by member index (stop members keep their index when ways are added). */
    private final Map<Integer, String> stopOutcomes = new HashMap<>();
    /** The summary of the last search, shown under the list while no stop is selected. */
    private String lastSearchSummary = "";
    private final HighlightHelper highlighter = new HighlightHelper();
    private final List<AbstractAction> editActions = new ArrayList<>();
    private final DataSetListenerAdapter dataListener = new DataSetListenerAdapter(e -> scheduleRebuild());
    private final DataSelectionListener selectionListener = e -> SwingUtilities.invokeLater(this::followMapSelection);
    private boolean rebuildScheduled;
    private boolean selectingInMap;
    private boolean firstLayout = true;

    private PtNetwork network;
    private RouteStrip strip;

    /** Opens the window for a route relation, or brings the open one to the front. */
    public static void open(Relation relation) {
        PtRouteEditorDialog dialog = OPEN.get(relation);
        if (dialog == null) {
            dialog = new PtRouteEditorDialog(relation);
            OPEN.put(relation, dialog);
        }
        dialog.setVisible(true);
        dialog.toFront();
    }

    /** Returns whether the window can show this relation. */
    public static boolean canOpen(Relation relation) {
        return relation != null && relation.getDataSet() != null && RouteUtils.isPTRoute(relation);
    }

    /** Returns the route this window is for. */
    public Relation getRelation() {
        return relation;
    }

    private PtRouteEditorDialog(Relation relation) {
        super(MainApplication.getMainFrame(), false);
        org.openstreetmap.josm.plugins.pt_assistant.utils.LetterIcons.apply(this, "PT",
            org.openstreetmap.josm.plugins.pt_assistant.utils.LetterIcons.PT);
        this.relation = relation;
        this.dataSet = relation.getDataSet();
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        leftHand.setSelected(DrivingSide.isLeftHand(relation));
        leftHand.setToolTipText(tr("Draw the stops on the left of the ways. The default comes from the GTFS operator "
            + "profile of the route''s operator."));
        leftHand.addActionListener(e -> rebuild());

        JPanel header = new JPanel();
        header.setLayout(new BoxLayout(header, BoxLayout.PAGE_AXIS));
        header.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        title.setFont(title.getFont().deriveFont(java.awt.Font.BOLD, 14f));
        title.setAlignmentX(LEFT_ALIGNMENT);
        lineBadges.setAlignmentX(LEFT_ALIGNMENT);
        notice.setAlignmentX(LEFT_ALIGNMENT);
        notice.setForeground(DirectionLook.PROBLEM);
        header.add(title);
        header.add(lineBadges);
        header.add(notice);

        unplacedList.setVisibleRowCount(3);
        JLabel unplacedRenderer = new JLabel();
        unplacedList.setCellRenderer((list, value, index, isSelected, focus) -> {
            String outcome = stopOutcomes.get(value.memberIndex());
            unplacedRenderer.setText(RouteStripPanel.stopLabel(value.stop()) + "  – "
                + tr("member {0}", value.memberIndex() + 1) + (outcome == null ? "" : "  – " + outcome));
            unplacedRenderer.setOpaque(isSelected);
            unplacedRenderer.setBackground(list.getSelectionBackground());
            return unplacedRenderer;
        });
        unplacedList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                showUnplacedStop(unplacedList.getSelectedValue(), !refillingUnplaced);
            }
        });
        unplacedList.setToolTipText(tr("Stop members of this route that could not be put on its ways between the "
            + "stops before and after them. Select one to see it on the map and where its way would go."));
        unplacedInfo.setEditable(false);
        unplacedInfo.setLineWrap(true);
        unplacedInfo.setWrapStyleWord(true);
        unplacedInfo.setOpaque(false);
        unplacedInfo.setFont(notice.getFont());
        unplacedInfo.setBorder(BorderFactory.createEmptyBorder(2, 0, 0, 0));
        addStopWay.setEnabled(false);
        downloadNearStop.setEnabled(false);
        unplacedPanel.add(new JLabel(tr("Stops not on the route''s ways:")), BorderLayout.NORTH);
        unplacedPanel.add(new JScrollPane(unplacedList), BorderLayout.CENTER);
        JPanel unplacedButtons = new JPanel(new java.awt.GridLayout(0, 1, 0, 2));
        unplacedButtons.add(new JButton(addStopWay));
        unplacedButtons.add(new JButton(downloadNearStop));
        unplacedButtons.add(new JButton(findStopWays));
        JPanel buttonsTop = new JPanel(new BorderLayout());
        buttonsTop.add(unplacedButtons, BorderLayout.NORTH);
        buttonsTop.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 0));
        unplacedPanel.add(buttonsTop, BorderLayout.EAST);
        unplacedPanel.add(unplacedInfo, BorderLayout.SOUTH);
        unplacedPanel.setBorder(BorderFactory.createEmptyBorder(0, 8, 6, 8));
        unplacedPanel.setAlignmentX(LEFT_ALIGNMENT);
        header.add(unplacedPanel);

        stripPanel.onSelection(item -> {
            updateActions();
            selectInMap(RouteStripPanel.primitiveOf(item));
        });
        stripPanel.onActivation(item -> {
            OsmPrimitive p = RouteStripPanel.primitiveOf(item);
            if (p != null) {
                AutoScaleAction.zoomTo(List.of(p));
            }
        });
        stripPanel.onHover(p -> {
            if (p == null) {
                highlighter.clear();
            } else {
                highlighter.highlightOnly(p);
            }
        });
        scroll.getVerticalScrollBar().setUnitIncrement(24);

        JPanel content = new JPanel(new BorderLayout());
        content.add(toolbar(), BorderLayout.NORTH);
        JPanel center = new JPanel(new BorderLayout());
        center.add(header, BorderLayout.NORTH);
        center.add(scroll, BorderLayout.CENTER);
        content.add(center, BorderLayout.CENTER);
        setContentPane(content);

        stripPanel.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "remove");
        stripPanel.getActionMap().put("remove", editActions.get(0));

        dataSet.addDataSetListener(dataListener);
        dataSet.addSelectionListener(selectionListener);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) {
                dataSet.removeDataSetListener(dataListener);
                dataSet.removeSelectionListener(selectionListener);
                highlighter.clear();
                OPEN.remove(relation);
            }
        });
        rebuild();
        setSize(new Dimension(820, 760));
        setLocationRelativeTo(getOwner());
    }

    // ------------------------------------------------------------------ actions

    private JToolBar toolbar() {
        JToolBar bar = new JToolBar();
        bar.setFloatable(false);
        editActions.add(action(trc("verb: take the way or stop out of the route", "Remove"), tr("Remove the selected way or stop from the route (Delete)"), this::removeSelected));
        editActions.add(action(tr("Move stop earlier"), tr("Move the selected stop before the previous stop in the member list"),
            () -> moveStop(-1)));
        editActions.add(action(tr("Move stop later"), tr("Move the selected stop after the next stop in the member list"),
            () -> moveStop(1)));
        editActions.add(action(tr("Sort stops"), tr("Order the stop members by where the stops lie along the ways"),
            this::sortStops));
        editActions.add(action(tr("Add selected stops"),
            tr("Add the platforms and stop positions selected in the map, at their place along the route"),
            this::addSelectedStops));
        editActions.add(action(tr("Add missing stops"),
            tr("Add the stops along the ways that the route does not have yet: only stop positions if the route has "
                + "no platforms, else what the GTFS profile asks"), this::addMissingStops));
        editActions.add(action(tr("Add selected ways"),
            tr("Insert the ways selected in the map after the selected way (or at the end)"), this::addSelectedWays));
        editActions.add(action(tr("Reverse"), tr("Reverse the order of the stops and the ways"), this::reverse));
        editActions.forEach(a -> bar.add(new JButton(a)));
        bar.addSeparator();
        bar.add(new JButton(action(tr("Relation editor"), tr("Open JOSM''s relation editor on this route, with the "
            + "selected way or stop selected"), this::openRelationEditor)));
        bar.add(new JButton(action(tr("Line diagram"), tr("Show all routes of this line as a schematic diagram"),
            this::openLineDiagram)));
        bar.addSeparator();
        bar.add(leftHand);
        return bar;
    }

    private static AbstractAction action(String name, String tooltip, Runnable run) {
        AbstractAction action = new AbstractAction(name) {
            private static final long serialVersionUID = 1L;

            @Override
            public void actionPerformed(ActionEvent e) {
                run.run();
            }
        };
        action.putValue(AbstractAction.SHORT_DESCRIPTION, tooltip);
        return action;
    }

    private void updateActions() {
        boolean editable = strip != null && strip.editable() && !relation.isDeleted();
        Object selected = stripPanel.selected();
        boolean stopSelected = selected instanceof RouteStrip.StopMark;
        editActions.get(0).setEnabled(editable && selected != null);
        editActions.get(1).setEnabled(editable && stopSelected);
        editActions.get(2).setEnabled(editable && stopSelected);
        for (int i = 3; i < editActions.size(); i++) {
            editActions.get(i).setEnabled(editable);
        }
    }

    private RouteMemberWriter.Stops stops() {
        return RouteMemberWriter.stops(relation.getMembers(), p -> network.stop(p));
    }

    private List<Double> positions(RouteMemberWriter.Stops stops) {
        List<Double> positions = new ArrayList<>();
        for (List<Integer> group : stops.groups()) {
            double position = Double.NaN;
            for (StopVisit visit : strip.trip().visits()) {
                if (group.contains(visit.memberIndex())) {
                    position = strip.position(visit);
                    break;
                }
            }
            positions.add(position);
        }
        return positions;
    }

    private int groupOf(RouteStrip.StopMark mark, RouteMemberWriter.Stops stops) {
        return stops.groupOf(mark.visit().memberIndex());
    }

    private void removeSelected() {
        Object selected = stripPanel.selected();
        if (selected instanceof RouteStrip.Row row) {
            apply(RouteMemberWriter.remove(relation.getMembers(), List.of(row.way().memberIndex())), tr("Remove way"));
        } else if (selected instanceof RouteStrip.StopMark mark) {
            RouteMemberWriter.Stops stops = stops();
            int group = groupOf(mark, stops);
            if (group >= 0) {
                apply(RouteMemberWriter.remove(relation.getMembers(), stops.groups().get(group)), tr("Remove stop"));
            }
        }
    }

    private void moveStop(int delta) {
        if (stripPanel.selected() instanceof RouteStrip.StopMark mark) {
            RouteMemberWriter.Stops stops = stops();
            int group = groupOf(mark, stops);
            if (group >= 0) {
                apply(RouteMemberWriter.moveStop(stops, group, delta), tr("Move stop"));
            }
        }
    }

    private void sortStops() {
        StopOrder order = StopOrder.of(relation);
        apply(order.sorted(), tr("Sort stops along the route"));
        if (order.state() == StopOrder.State.WAYS_DIFFER) {
            notice.setText(tr("The ways run the wrong way past some of the stops. The order of the stops was kept."));
        }
    }

    private void reverse() {
        apply(RouteMemberWriter.reverse(stops()), tr("Reverse route"));
    }

    private void addSelectedWays() {
        Set<OsmPrimitive> members = relation.getMemberPrimitives();
        List<Way> ways = dataSet.getSelectedWays().stream().filter(w -> !members.contains(w) && w.isUsable()).toList();
        if (ways.isEmpty()) {
            notice.setText(tr("Select ways in the map that are not yet in the route."));
            return;
        }
        int after = stripPanel.selected() instanceof RouteStrip.Row row ? row.way().memberIndex() : -1;
        apply(RouteMemberWriter.insertWays(relation.getMembers(), after, ways),
            trn("Add {0} way", "Add {0} ways", ways.size(), ways.size()));
    }

    private void addSelectedStops() {
        Set<OsmPrimitive> members = relation.getMemberPrimitives();
        List<OsmPrimitive> positions = new ArrayList<>();
        List<OsmPrimitive> platforms = new ArrayList<>();
        for (OsmPrimitive p : dataSet.getSelected()) {
            if (members.contains(p) || !p.isUsable()) {
                continue;
            }
            if (p instanceof Node && p.hasTag("public_transport", "stop_position")) {
                positions.add(p);
            } else if (p.hasTag("public_transport", "platform") || p.hasTag("highway", "bus_stop")
                    || p.hasTag("railway", "platform")) {
                platforms.add(p);
            }
        }
        if (positions.isEmpty() && platforms.isEmpty()) {
            notice.setText(tr("Select platforms or stop positions in the map that are not yet in the route."));
            return;
        }
        List<List<RelationMember>> groups = new ArrayList<>();
        List<Double> at = new ArrayList<>();
        Set<OsmPrimitive> paired = new LinkedHashSet<>();
        for (OsmPrimitive position : positions) {
            OsmPrimitive platform = nearest(position, platforms, paired, 40);
            List<RelationMember> group = new ArrayList<>();
            group.add(new RelationMember("stop", position));
            if (platform != null) {
                paired.add(platform);
                group.add(new RelationMember("platform", platform));
            }
            groups.add(group);
            at.add(pathPosition(position));
        }
        for (OsmPrimitive platform : platforms) {
            if (!paired.contains(platform)) {
                groups.add(List.of(new RelationMember("platform", platform)));
                at.add(pathPosition(platform));
            }
        }
        RouteMemberWriter.Stops stops = stops();
        apply(RouteMemberWriter.insertStops(stops, positions(stops), groups, at),
            trn("Add {0} stop", "Add {0} stops", groups.size(), groups.size()));
    }

    private void addMissingStops() {
        MissingStops.Result found = MissingStops.of(relation, MissingStops.styleFor(relation, relation.getMembers()),
            !MissingStops.isOneSided(relation), MissingStops.DEFAULT_METRES);
        if (!found.added().isEmpty()) {
            apply(found.members(), tr("Add missing stops"));
            dataSet.setSelected(found.added().stream().map(RelationMember::getMember).toList());
        }
        notice.setText(SuggestStopsAction.message(found));
    }

    private static OsmPrimitive nearest(OsmPrimitive from, List<OsmPrimitive> candidates, Set<OsmPrimitive> taken,
            double maxMetres) {
        LatLon a = center(from);
        OsmPrimitive best = null;
        double bestDistance = maxMetres;
        for (OsmPrimitive c : candidates) {
            LatLon b = center(c);
            if (a != null && b != null && !taken.contains(c) && a.greatCircleDistance(b) < bestDistance) {
                best = c;
                bestDistance = a.greatCircleDistance(b);
            }
        }
        return best;
    }

    private static LatLon center(OsmPrimitive p) {
        if (p instanceof Node n) {
            return n.isLatLonKnown() ? n.getCoor() : null;
        }
        BBox box = p.getBBox();
        return box != null && box.isValid() ? box.getCenter() : null;
    }

    /** Returns the position along the path (row + fraction) of the path node nearest to the primitive. */
    private double pathPosition(OsmPrimitive p) {
        LatLon at = center(p);
        double best = Double.MAX_VALUE;
        double position = strip.rows().size();
        if (at == null) {
            return position;
        }
        for (RouteStrip.Row row : strip.rows()) {
            TripWay tw = row.way();
            List<Node> nodes = tw.way().known() ? tw.way().nodes() : tw.way().way().getNodes();
            for (int i = 0; i < nodes.size(); i++) {
                Node n = nodes.get(i);
                if (n == p) {
                    return row.index() + (nodes.size() < 2 ? 0.5 : i / (double) (nodes.size() - 1));
                }
                if (n.isLatLonKnown()) {
                    double d = at.greatCircleDistance(n.getCoor());
                    if (d < best) {
                        best = d;
                        position = row.index() + (nodes.size() < 2 ? 0.5 : i / (double) (nodes.size() - 1));
                    }
                }
            }
        }
        return position;
    }

    private void apply(List<RelationMember> edited, String description) {
        if (edited.equals(relation.getMembers())) {
            return;
        }
        List<RelationMember> members = EndStopRoles.afterChange(relation, edited,
            GtfsOperatorProfile.wantsEndStopRoles());
        notice.setForeground(DirectionLook.PROBLEM);
        UndoRedoHandler.getInstance().add(new ChangeMembersCommand(relation, members) {
            @Override
            public String getDescriptionText() {
                return description;
            }
        });
        notice.setText("");
    }

    // ------------------------------------------------------------------ ways for unplaced stops

    /** The members of each unplaced stop, the stop_position first (it pins the way best). */
    private Map<StopVisit, List<RelationMember>> unplacedStopMembers(Trip trip, Set<Integer> only) {
        Map<StopVisit, List<RelationMember>> out = new java.util.LinkedHashMap<>();
        for (StopVisit v : trip.visits()) {
            if (v.placed() || (only != null && !only.contains(v.memberIndex()))) {
                continue;
            }
            List<RelationMember> ms = membersOf(v);
            if (!ms.isEmpty()) {
                out.put(v, ms);
            }
        }
        return out;
    }

    /** Returns the members of a stop visit, the stop_position first. */
    private List<RelationMember> membersOf(StopVisit v) {
        List<RelationMember> ms = new ArrayList<>();
        for (RelationMember m : relation.getMembers()) {
            if (m.getMember() == v.stop().stopPosition()) {
                ms.add(0, m);
            } else if (m.getMember() == v.stop().platform()) {
                ms.add(m);
            }
        }
        return ms;
    }

    /** Returns the way the stop lies on in the loaded data (as the routing helper finds it), or null. */
    private Way wayOf(StopVisit v) {
        for (RelationMember m : membersOf(v)) {
            Way way = StopWayFinder.find(relation, m);
            if (way != null) {
                return way;
            }
        }
        return null;
    }

    /**
     * Shows an unplaced stop: selects it (and the way it lies on) on the map, says why it is not placed and where its
     * way would go.
     */
    private void showUnplacedStop(StopVisit v, boolean zoom) {
        selectedStopWay = null;
        addStopWay.setEnabled(false);
        downloadNearStop.setEnabled(false);
        if (v == null || strip == null) {
            unplacedInfo.setText(lastSearchSummary);
            return;
        }
        Way way = wayOf(v);
        UnplacedStopWays.Placement placement = way == null ? null : UnplacedStopWays.preview(strip.trip(), v, way);
        unplacedInfo.setText(placementText(v, placement));
        boolean addable = placement != null && strip.editable() && placement.kind() != UnplacedStopWays.Kind.IN_ROUTE
            && placement.kind() != UnplacedStopWays.Kind.IN_ROUTE_ELSEWHERE;
        selectedStopWay = addable ? way : null;
        addStopWay.setEnabled(addable);
        downloadNearStop.setEnabled(strip.editable());

        List<OsmPrimitive> show = new ArrayList<>();
        for (RelationMember m : membersOf(v)) {
            show.add(m.getMember());
        }
        if (way != null) {
            show.add(way);
        }
        if (show.isEmpty()) {
            return;
        }
        selectingInMap = true;
        try {
            dataSet.setSelected(show);
        } finally {
            selectingInMap = false;
        }
        if (zoom && MainApplication.getMap() != null) {
            AutoScaleAction.zoomTo(show);
        }
    }

    private String placementText(StopVisit v, UnplacedStopWays.Placement pl) {
        StopVisit before = pl != null ? pl.previous() : previousPlaced(v, -1);
        StopVisit after = pl != null ? pl.next() : previousPlaced(v, 1);
        String between = before != null && after != null
            ? tr("between {0} and {1}", RouteStripPanel.stopLabel(before.stop()), RouteStripPanel.stopLabel(after.stop()))
            : before != null ? tr("after {0}", RouteStripPanel.stopLabel(before.stop()))
            : after != null ? tr("before {0}", RouteStripPanel.stopLabel(after.stop())) : tr("on this route");
        String why = tr("The route''s ways {0} do not pass its stop_position, nor come within {1} m of its platform.",
            between, 30);
        if (pl == null) {
            return why + " " + tr("No suitable way lies near it in the loaded data: download the ways near it.");
        }
        String way = RouteStripPanel.wayName(pl.way());
        int total = strip.trip().ways().size();
        return switch (pl.kind()) {
            case BEFORE, AFTER -> {
                TripWay next = strip.trip().ways().get(pl.pathWay());
                int position = pl.pathWay() + (pl.kind() == UnplacedStopWays.Kind.AFTER ? 2 : 1);
                yield why + " " + (pl.kind() == UnplacedStopWays.Kind.AFTER
                    ? tr("It lies on {0}, which is not in the route. Added, it becomes way {1} of {2}, right after {3}.",
                        way, position, total + 1, RouteStripPanel.wayName(next.way().way()))
                    : tr("It lies on {0}, which is not in the route. Added, it becomes way {1} of {2}, right before {3}.",
                        way, position, total + 1, RouteStripPanel.wayName(next.way().way())));
            }
            case IN_ORDER -> {
                if (pl.pathWay() < 0) {
                    yield why + " " + tr("It lies on {0}, which is not in the route and joins none of its ways. "
                        + "Its stop comes before the others, so added, it becomes the first way: the route then "
                        + "needs the ways from there to way 2.", way);
                }
                yield why + " " + tr("It lies on {0}, which is not in the route and joins none of the route''s ways "
                    + "{1}. Added in the order of the stops, it becomes way {2} of {3}, after {4}: the route then needs "
                    + "the ways around it.", way, between, pl.pathWay() + 2, total + 1,
                    RouteStripPanel.wayName(strip.trip().ways().get(pl.pathWay()).way().way()));
            }
            case AT_END -> why + " " + tr("It lies on {0}, which is not in the route and joins none of the "
                + "route''s ways {1}. Added, it goes after the last way (way {2}): the route then needs the ways in "
                + "between.", way, between, total + 1);
            case IN_ROUTE_ELSEWHERE -> why + " " + tr("It lies on {0}, which the route already uses as way {1}, but "
                + "not {2}: the stop is probably listed in the wrong place among the stops, or belongs to the other "
                + "direction.", way, pl.pathWay() + 1, between);
            default -> why + " " + tr("It lies on {0}, way {1} of the route: check where the stop is drawn and which "
                + "part of the way the route takes.", way, pl.pathWay() + 1);
        };
    }

    /** Returns the nearest placed visit before (step -1) or after (step 1) {@code v}. */
    private StopVisit previousPlaced(StopVisit v, int step) {
        List<StopVisit> visits = strip.trip().visits();
        for (int q = visits.indexOf(v) + step; q >= 0 && q < visits.size(); q += step) {
            if (visits.get(q).placed()) {
                return visits.get(q);
            }
        }
        return null;
    }

    private void addWayOfSelectedStop() {
        StopVisit v = unplacedList.getSelectedValue();
        if (v == null || selectedStopWay == null || strip == null) {
            return;
        }
        UnplacedStopWays.Result result = UnplacedStopWays.plan(relation, strip.trip(), Map.of(v, selectedStopWay));
        if (result.added() == 0) {
            return;
        }
        stopOutcomes.put(v.memberIndex(), tr("way added: {0}", RouteStripPanel.wayName(selectedStopWay)));
        selectAfterMember = v.memberIndex();
        apply(result.members(), tr("Add the way of stop {0}", RouteStripPanel.stopLabel(v.stop())));
        notice.setForeground(Color.DARK_GRAY);
        notice.setText(tr("Added {0} to the route.", RouteStripPanel.wayName(selectedStopWay)));
    }

    private void downloadNearSelectedStop() {
        StopVisit v = unplacedList.getSelectedValue();
        if (v != null) {
            findWays(Set.of(v.memberIndex()), false);
        }
    }

    private void findWaysForUnplacedStops() {
        findWays(null, true);
    }

    /**
     * Downloads the ways near unplaced stops, then adds their ways or (with {@code add} false) only shows them.
     *
     * @param only the member indexes of the stops to look at, or null for all
     */
    private void findWays(Set<Integer> only, boolean add) {
        Trip trip = PtNetwork.build(List.of(relation)).trip(relation);
        notice.setForeground(DirectionLook.PROBLEM);
        if (trip == null) {
            notice.setText(tr("This route has no complete ways to draw. Download its members first."));
            return;
        }
        Map<StopVisit, List<RelationMember>> stops = unplacedStopMembers(trip, only);
        if (only == null) {
            stopOutcomes.clear();
            lastSearchSummary = "";
        }
        List<LatLon> points = new ArrayList<>();
        for (List<RelationMember> ms : stops.values()) {
            for (RelationMember m : ms) {
                BBox box = m.getMember().getBBox();
                if (box.isValid()) {
                    points.add(box.getCenter());
                }
            }
        }
        if (points.isEmpty()) {
            notice.setText(tr("The stops not on the route have no position to search around (are they downloaded?)."));
            return;
        }
        String mode = relation.get("route");
        findStopWays.setEnabled(false);
        downloadNearStop.setEnabled(false);
        notice.setForeground(Color.DARK_GRAY);
        notice.setText(trn("Downloading the ways within {0} m of {1} stop…",
            "Downloading the ways within {0} m of {1} stops…", stops.size(), (int) StopWayFetcher.RADIUS_METRES,
            stops.size()));
        MainApplication.worker.submit(() -> {
            try {
                DataSet fresh = StopWayFetcher.fetch(points, mode);
                SwingUtilities.invokeLater(() -> addWaysForUnplacedStops(fresh, only, add));
            } catch (java.io.IOException | RuntimeException e) {
                Logging.warn(e);
                SwingUtilities.invokeLater(() -> {
                    notice.setForeground(DirectionLook.PROBLEM);
                    notice.setText(tr("Could not download the ways near the stops: {0}", e.getMessage()));
                    findStopWays.setEnabled(true);
                    downloadNearStop.setEnabled(true);
                });
            }
        });
    }

    private void addWaysForUnplacedStops(DataSet fresh, Set<Integer> only, boolean add) {
        findStopWays.setEnabled(true);
        downloadNearStop.setEnabled(true);
        notice.setForeground(DirectionLook.PROBLEM);
        if (relation.isDeleted() || relation.getDataSet() == null) {
            return;
        }
        OsmDataLayer layer = MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class).stream()
            .filter(l -> l.getDataSet() == dataSet).findFirst().orElse(null);
        if (layer != null) {
            layer.mergeFrom(fresh);
        } else {
            new org.openstreetmap.josm.data.osm.DataSetMerger(dataSet, fresh).merge();
        }

        Trip trip = PtNetwork.build(List.of(relation)).trip(relation);
        if (trip == null) {
            return;
        }
        Map<StopVisit, List<RelationMember>> stops = unplacedStopMembers(trip, only);
        Map<StopVisit, Way> found = new HashMap<>();
        List<OsmCacheDb.StopWayRow> rows = new ArrayList<>();
        List<OsmCacheDb.ObjRef> refs = new ArrayList<>();
        int none = 0;
        for (Map.Entry<StopVisit, List<RelationMember>> e : stops.entrySet()) {
            Way way = null;
            for (RelationMember m : e.getValue()) {
                way = StopWayFinder.find(relation, m);
                if (way != null) {
                    break;
                }
            }
            if (way != null) {
                found.put(e.getKey(), way);
            } else {
                none++;
            }
            stopOutcomes.put(e.getKey().memberIndex(), outcome(trip, e.getKey(), way, add));
            for (RelationMember m : e.getValue()) {
                OsmPrimitive stop = m.getMember();
                if (stop.isNew()) {
                    continue;
                }
                refs.add(new OsmCacheDb.ObjRef(stop instanceof Node ? "n" : stop instanceof Way ? "w" : "r",
                    stop.getUniqueId()));
                List<StopWayFinder.Candidate> near = StopWayFinder.candidates(relation, m,
                    StopWayFetcher.RADIUS_METRES);
                for (int i = 0; i < near.size(); i++) {
                    Way w = near.get(i).way();
                    if (!w.isNew()) {
                        rows.add(OsmCacheDb.stopWayRow(stop, w, i, near.get(i).distanceMetres(), w == way));
                    }
                }
            }
        }
        if (DuckDbBridge.isAvailable() && !refs.isEmpty()) {
            MainApplication.worker.submit(() -> {
                try {
                    OsmCacheDb.storeStopWays(refs, rows);
                } catch (java.sql.SQLException | RuntimeException ex) {
                    Logging.warn(ex);
                }
            });
        }

        if (!add) {
            // only look: the data listener rebuilds the view, which shows the stop again with what was found
            notice.setForeground(Color.DARK_GRAY);
            notice.setText(found.isEmpty() ? tr("No suitable way within {0} m of the stop.",
                (int) StopWayFetcher.RADIUS_METRES) : tr("Downloaded the ways near the stop."));
            StopVisit selected = unplacedList.getSelectedValue();
            SwingUtilities.invokeLater(() -> showUnplacedStop(selected == null ? null
                : visitAt(selected.memberIndex()), false));
            return;
        }
        UnplacedStopWays.Result result = UnplacedStopWays.plan(relation, trip, found);
        int added = result.added();
        if (added > 0) {
            apply(result.members(), trn("Add {0} way for stops not on the route", "Add {0} ways for stops not on the route",
                added, added));
        }
        StringBuilder msg = new StringBuilder();
        if (added == 0) {
            msg.append(tr("No ways added."));
        } else {
            msg.append(trn("{0} way added", "{0} ways added", added, added));
            List<String> notes = new ArrayList<>();
            if (!result.inOrder().isEmpty()) {
                notes.add(trn("{0} in the order of the stops: it joins no way of the route yet",
                    "{0} in the order of the stops: they join no way of the route yet", result.inOrder().size(),
                    result.inOrder().size()));
            }
            if (!result.atEnd().isEmpty()) {
                notes.add(trn("{0} at the end: its stop comes after the others", "{0} at the end: their stops come "
                    + "after the others", result.atEnd().size(), result.atEnd().size()));
            }
            if (!notes.isEmpty()) {
                msg.append(" (").append(String.join("; ", notes)).append(')');
            }
            msg.append('.');
        }
        if (!result.alreadyInRoute().isEmpty()) {
            msg.append(' ').append(trn("{0} stop lies on a way already in the route (check the way''s direction or "
                + "the stop''s position).", "{0} stops lie on ways already in the route (check the ways'' direction "
                + "or the stops'' positions).", result.alreadyInRoute().size(), result.alreadyInRoute().size()));
        }
        if (none > 0) {
            msg.append(' ').append(trn("No suitable way found for {0} stop.", "No suitable way found for {0} stops.",
                none, none));
        }
        notice.setText(msg.toString());
        notice.setToolTipText(msg.toString());
        lastSearchSummary = msg + " " + tr("The list shows what was found for each stop.");
        if (unplacedList.getSelectedValue() == null) {
            unplacedInfo.setText(lastSearchSummary);
        }
        unplacedList.repaint();
    }

    /** Returns what a search found for one stop, for the list. */
    private String outcome(Trip trip, StopVisit v, Way way, boolean added) {
        if (way == null) {
            return tr("no suitable way found near it");
        }
        String name = RouteStripPanel.wayName(way);
        return switch (UnplacedStopWays.preview(trip, v, way).kind()) {
            case IN_ROUTE_ELSEWHERE -> tr("lies on {0}, used elsewhere in the route: listed in the wrong place?", name);
            case IN_ROUTE -> tr("lies on {0}, already in the route here: check its position", name);
            case IN_ORDER -> added ? tr("way added in stop order: {0}", name)
                : tr("its way {0} would go in stop order (it joins no way of the route yet)", name);
            case AT_END -> added ? tr("way added at the end: {0}", name) : tr("its way {0} would go at the end", name);
            default -> added ? tr("way added: {0}", name) : tr("its way {0} can be added", name);
        };
    }

    private void openRelationEditor() {
        OsmDataLayer layer = MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class).stream()
            .filter(l -> l.getDataSet() == dataSet).findFirst().orElse(null);
        if (layer == null) {
            return;
        }
        Collection<RelationMember> selectedMembers = new ArrayList<>();
        Object selected = stripPanel.selected();
        if (selected instanceof RouteStrip.Row row && row.way().memberIndex() < relation.getMembersCount()) {
            selectedMembers.add(relation.getMember(row.way().memberIndex()));
        } else if (selected instanceof RouteStrip.StopMark mark) {
            RouteMemberWriter.Stops stops = stops();
            int group = groupOf(mark, stops);
            if (group >= 0) {
                stops.groups().get(group).forEach(i -> selectedMembers.add(relation.getMember(i)));
            }
        }
        RelationEditor.getEditor(layer, relation, selectedMembers).setVisible(true);
    }

    private void openLineDiagram() {
        if (strip == null) {
            return;
        }
        LineDiagramDialog.open(dataSet, strip.trip().line());
    }

    // ------------------------------------------------------------------ syncing

    private void scheduleRebuild() {
        if (!rebuildScheduled) {
            rebuildScheduled = true;
            SwingUtilities.invokeLater(() -> {
                rebuildScheduled = false;
                rebuild();
            });
        }
    }

    private void rebuild() {
        if (relation.isDeleted() || relation.getDataSet() == null) {
            dispose();
            return;
        }
        network = PtNetwork.forDataSet(dataSet);
        Trip trip = network.trip(relation);
        String name = TransportNameFormat.name(relation);
        setTitle(tr("PT route: {0}", name != null ? name : "#" + relation.getUniqueId()));
        title.setText(name != null ? name : tr("Route #{0}", relation.getUniqueId()));
        lineBadges.removeAll();
        if (trip == null) {
            strip = null;
            stripPanel.setStrip(null);
            notice.setText(tr("This route has no complete ways to draw. Download its members first."));
            unplacedPanel.setVisible(false);
            updateActions();
            return;
        }
        strip = new RouteStrip(trip, leftHand.isSelected());
        LineInfo info = trip.line().info();
        lineBadges.add(LineBadges.badge(info));
        lineBadges.add(new JLabel(info.routeMaster() == null
            ? tr("Stops: {0}, ways: {1}, legs: {2}", trip.visits().size(), trip.ways().size(), trip.legs().size())
            : trn("Stops: {0}, ways: {1}, legs: {2} · line has {3} route",
                "Stops: {0}, ways: {1}, legs: {2} · line has {3} routes", trip.line().trips().size(),
                trip.visits().size(), trip.ways().size(), trip.legs().size(), trip.line().trips().size())));
        lineBadges.revalidate();
        if (!strip.editable()) {
            notice.setText(tr("This route consists of sub-relations; edit it in the relation editor."));
        } else if (notice.getText().startsWith(tr("This route"))) {
            notice.setText("");
        }
        StopVisit wasSelected = unplacedList.getSelectedValue();
        refillingUnplaced = true;
        try {
            unplacedModel.clear();
            strip.unplaced().forEach(unplacedModel::addElement);
            unplacedPanel.setVisible(!strip.unplaced().isEmpty());
            StopVisit again = wasSelected == null ? null : visitAt(wasSelected.memberIndex());
            if (selectAfterMember >= 0) {
                again = nextUnplacedAfter(selectAfterMember);
                selectAfterMember = -1;
                if (again != null) {
                    // move on to the next stop, and show it
                    refillingUnplaced = false;
                }
            }
            if (again != null) {
                unplacedList.setSelectedValue(again, false);
            } else {
                unplacedList.clearSelection();
                showUnplacedStop(null, false);
            }
        } finally {
            refillingUnplaced = false;
        }
        findStopWays.setEnabled(strip.editable());
        stripPanel.setStrip(strip);
        updateActions();
        if (firstLayout) {
            firstLayout = false;
            // the trip starts at the bottom
            SwingUtilities.invokeLater(() -> scroll.getVerticalScrollBar().setValue(scroll.getVerticalScrollBar().getMaximum()));
        }
    }

    /** Returns the first unplaced visit listed after the stop at {@code memberIndex}, else the first one, or null. */
    private StopVisit nextUnplacedAfter(int memberIndex) {
        List<StopVisit> unplaced = strip.unplaced();
        return unplaced.stream().filter(x -> x.memberIndex() > memberIndex).findFirst()
            .orElse(unplaced.stream().filter(x -> x.memberIndex() != memberIndex).findFirst().orElse(null));
    }

    /** Returns the unplaced visit of the current strip for a member index, or null. */
    private StopVisit visitAt(int memberIndex) {
        if (strip == null) {
            return null;
        }
        return strip.unplaced().stream().filter(x -> x.memberIndex() == memberIndex).findFirst().orElse(null);
    }

    private void selectInMap(OsmPrimitive primitive) {
        if (primitive == null || primitive.getDataSet() != dataSet) {
            return;
        }
        selectingInMap = true;
        try {
            dataSet.setSelected(primitive);
        } finally {
            selectingInMap = false;
        }
    }

    private void followMapSelection() {
        if (selectingInMap || strip == null || !isVisible()) {
            return;
        }
        Collection<OsmPrimitive> selection = dataSet.getSelected();
        if (selection.size() != 1) {
            return;
        }
        OsmPrimitive p = selection.iterator().next();
        RouteStrip.StopMark mark = strip.markOf(p);
        if (mark != null) {
            stripPanel.reveal(mark);
        } else if (p instanceof Way w && strip.rowOf(w) >= 0) {
            stripPanel.reveal(strip.rows().get(strip.rowOf(w)));
        }
        updateActions();
    }
}
