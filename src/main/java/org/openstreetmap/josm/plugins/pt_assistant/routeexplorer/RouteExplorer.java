// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.routeexplorer;

import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import javax.swing.JOptionPane;

import com.drew.lang.annotations.NotNull;
import org.openstreetmap.josm.actions.relation.AbstractRelationAction;
import org.openstreetmap.josm.data.osm.AbstractPrimitive;
import org.openstreetmap.josm.data.osm.DataSelectionListener;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.dialogs.relation.DownloadRelationMemberTask;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.network.Leg;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.transportmode.ITransportMode;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.transportmode.TransportModes;
import org.openstreetmap.josm.plugins.pt_assistant.utils.DialogUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;
import org.openstreetmap.josm.tools.I18n;

public class RouteExplorer implements DataSelectionListener {
    public record RouteSegment(RelationMember sourceMember, List<Way> ways) {
        public String label(int index, int total) {
            OsmPrimitive primitive = sourceMember != null ? sourceMember.getMember() : ways.get(0);
            String name = primitive != null ? primitive.get("name") : null;
            String base = "Segment " + (index + 1) + '/' + total;
            if (name != null && !name.isBlank()) {
                return base + ": " + name;
            }
            return base + (primitive != null ? ": #" + primitive.getId() : "");
        }
    }

    @NotNull
    private Optional<ITransportMode> activeTransportMode = Optional.empty();

    private final RouteExplorerPanel routingHelperPanel = new RouteExplorerPanel(this);

    @NotNull
    private Optional<Relation> currentRelation = Optional.empty();

    @NotNull
    private Optional<RelationMember> currentMember = Optional.empty();

    private int currentWayIndex = -1;
    private int currentSegmentIndex = -1;
    private int currentLegIndex = -1;

    @Override
    public void selectionChanged(final SelectionChangeEvent event) {
        final MapFrame mapframe = MainApplication.getMap();
        if (mapframe != null) {
            final Optional<Relation> singleRelationSelection = Optional.of(event.getSelection())
                .filter(selection -> selection.size() == 1)
                .map(selection -> selection.iterator().next())
                .map(selectedPrimitive -> selectedPrimitive instanceof Relation r ? r : null)
                .filter(RouteUtils::isRoute);
            show(mapframe, singleRelationSelection, PTProperties.SHOW_WAY_TRAVERSAL.get());
        }
    }

    /** Makes a route the one to step along. The panel is there only for a route, and only if {@code visible}. */
    private void show(MapFrame mapframe, Optional<Relation> route, boolean visible) {
        this.currentRelation = route;
        this.currentMember = Optional.empty();
        this.currentWayIndex = -1;
        this.currentSegmentIndex = -1;
        this.currentLegIndex = -1;
        this.activeTransportMode = currentRelation.flatMap(relation -> TransportModes.ALL.stream().filter(it -> it.canBeUsedForRelation(relation)).findFirst());
        // also when it stays hidden, so that nothing of the previous route stays highlighted
        routingHelperPanel.onRelationChange(route.orElse(null), activeTransportMode);
        if (route.isEmpty() || !visible) {
            mapframe.removeTopPanel(RouteExplorerPanel.class);
        } else if (mapframe.getTopPanel(RouteExplorerPanel.class) == null) {
            mapframe.addTopPanel(routingHelperPanel);
        }
    }

    /** "Way traversal" for the route selected in the relation list: shows the panel, also if it is switched off. */
    public final class ShowAction extends AbstractRelationAction {
        private static final long serialVersionUID = 1L;

        public ShowAction() {
            putValue(NAME, I18n.tr("Way traversal"));
            putValue(SHORT_DESCRIPTION, I18n.tr("Show the panel above the map for stepping along the ways, segments and stops "
                + "of the selected route"));
        }

        private Optional<Relation> route() {
            return relations.size() == 1 && relations.iterator().next() instanceof Relation r && RouteUtils.isRoute(r)
                ? Optional.of(r) : Optional.empty();
        }

        @Override
        protected void updateEnabledState() {
            setEnabled(route().isPresent());
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            MapFrame map = MainApplication.getMap();
            if (map != null && route().isPresent()) {
                show(map, route(), true);
            }
        }
    }

    public void goToFirstWay() {
        final Optional<Relation> currentRelation = this.currentRelation;
        final long missingMembersCount = currentRelation
            .map(it ->
                it.getMembers().stream()
                    .filter(member -> member.getMember().isIncomplete())
                    .count()
            )
            .orElse(0L);
        if (missingMembersCount > 0) {
            if (
                DialogUtils.showYesNoQuestion(
                    routingHelperPanel,
                    I18n.tr("Relation is incomplete"),
                    I18n.trn(
                        "The relation has {0} missing member. Would you like to download the missing member now?",
                        "The relation has {0} missing members. Would you like to download the missing members now?",
                        missingMembersCount,
                        missingMembersCount
                    )
                )
            ) {
                final Future<?> f = MainApplication.worker.submit(new DownloadRelationMemberTask(
                    currentRelation.get(),
                    currentRelation.get().getMembers().stream()
                        .map(RelationMember::getMember)
                        .filter(AbstractPrimitive::isIncomplete)
                        .collect(Collectors.toSet()),
                    MainApplication.getLayerManager().getActiveDataLayer()
                ));
                MainApplication.worker.submit(() -> {
                    try {
                        f.get();

                        // try again, now the missingMembersCount should be 0, so we should go to the else-branch this time
                        GuiHelper.runInEDT(this::goToFirstWay);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        GuiHelper.runInEDT(() -> JOptionPane.showMessageDialog(
                            routingHelperPanel,
                            I18n.tr("The download of missing members has failed!"),
                            I18n.tr("Download failed"),
                            JOptionPane.ERROR_MESSAGE
                        ));
                    } catch (CancellationException | ExecutionException e) {
                        GuiHelper.runInEDT(() -> JOptionPane.showMessageDialog(
                            routingHelperPanel,
                            I18n.tr("The download of missing members has failed!"),
                            I18n.tr("Download failed"),
                            JOptionPane.ERROR_MESSAGE
                        ));
                    }
                });
            }
        } else {
            final List<RelationMember> wayMembers = currentRelation.map(RouteExplorer::collectWayMembers).orElse(Collections.emptyList());
            this.currentMember = wayMembers.stream().findFirst();
            this.currentWayIndex = wayMembers.isEmpty() ? -1 : 0;
            this.currentSegmentIndex = -1;
            if (wayMembers.isEmpty()) {
                JOptionPane.showMessageDialog(
                    routingHelperPanel,
                    I18n.tr("No way found to traverse"),
                    I18n.tr("Could not find a way to traverse"),
                    JOptionPane.ERROR_MESSAGE
                );
            } else {
                showWayAt(currentRelation.get(), wayMembers, 0);
            }
        }
    }

    public void goToPreviousGap() {
        goToGap(-1);
    }

    public void goToNextGap() {
        goToGap(1);
    }

    /** Opens the current relation in the PT route editor window. */
    public void openPtEditor() {
        currentRelation.filter(org.openstreetmap.josm.plugins.pt_assistant.editor.PtRouteEditorDialog::canOpen)
            .ifPresent(r -> org.openstreetmap.josm.plugins.pt_assistant.editor.MemberLoader.open(List.of(r)));
    }

    public void goToPreviousLeg() {
        goNLegsForward(-1);
    }

    public void goToNextLeg() {
        goNLegsForward(1);
    }

    /** Returns the trip of the current relation in the network of its data set, if it is a PT route. */
    private Optional<TripNavigator> navigator(Relation relation) {
        if (relation.getDataSet() == null) {
            return Optional.empty();
        }
        Trip trip = PtNetwork.forDataSet(relation.getDataSet()).trip(relation);
        return Optional.ofNullable(trip).filter(t -> !t.ways().isEmpty()).map(TripNavigator::new);
    }

    /** Returns the trip way index of the active way, or -1. */
    private int currentTripWay(TripNavigator nav, List<RelationMember> wayMembers) {
        if (currentWayIndex < 0 || currentWayIndex >= wayMembers.size()) {
            return -1;
        }
        Way way = wayMembers.get(currentWayIndex).getWay();
        int occurrence = 0;
        for (int i = 0; i < currentWayIndex; i++) {
            if (wayMembers.get(i).getWay() == way) {
                occurrence++;
            }
        }
        for (int i = 0; i < nav.trip().ways().size(); i++) {
            if (nav.trip().ways().get(i).way().way() == way && occurrence-- == 0) {
                return i;
            }
        }
        return -1;
    }

    /** Makes trip way {@code tripWay} the active way member. */
    private void setCurrentTripWay(TripNavigator nav, List<RelationMember> wayMembers, int tripWay) {
        Way way = nav.trip().ways().get(tripWay).way().way();
        int occurrence = 0;
        for (int i = 0; i < tripWay; i++) {
            if (nav.trip().ways().get(i).way().way() == way) {
                occurrence++;
            }
        }
        for (int i = 0; i < wayMembers.size(); i++) {
            if (wayMembers.get(i).getWay() == way && occurrence-- == 0) {
                currentWayIndex = i;
                currentMember = Optional.of(wayMembers.get(i));
                return;
            }
        }
    }

    private static void endReached() {
        new Notification(I18n.tr("You reached the end of the route")).setIcon(JOptionPane.INFORMATION_MESSAGE).setDuration(Notification.TIME_SHORT).show();
    }

    private void goNLegsForward(final int n) {
        currentRelation.ifPresent(relation -> {
            Optional<TripNavigator> nav = navigator(relation);
            if (nav.isEmpty() || nav.get().legs().isEmpty()) {
                new Notification(I18n.tr("This route has no two stops on its ways to go from one to the other"))
                    .setIcon(JOptionPane.INFORMATION_MESSAGE).setDuration(Notification.TIME_SHORT).show();
                return;
            }
            List<Leg> legs = nav.get().legs();
            final List<RelationMember> wayMembers = collectWayMembers(relation);
            int base = currentLegIndex;
            if (base < 0 || base >= legs.size()) {
                int at = nav.get().legAt(Math.max(0, currentTripWay(nav.get(), wayMembers)));
                base = currentWayIndex < 0 ? (n > 0 ? -1 : legs.size()) : (n > 0 ? at - 1 : at + 1);
            }
            int target = base + n;
            if (target < 0 || target >= legs.size()) {
                endReached();
                return;
            }
            currentLegIndex = target;
            currentSegmentIndex = -1;
            Leg leg = legs.get(target);
            if (leg.fromWay() >= 0) {
                setCurrentTripWay(nav.get(), wayMembers, leg.fromWay());
            }
            routingHelperPanel.onLegChange(relation, leg, target, legs.size(), membersOf(wayMembers, nav.get(),
                leg.fromWay(), leg.toWay()));
        });
    }

    private void goToGap(final int n) {
        currentRelation.ifPresent(relation -> {
            final List<RelationMember> wayMembers = collectWayMembers(relation);
            Optional<TripNavigator> nav = navigator(relation);
            int target;
            if (nav.isPresent()) {
                int from = currentTripWay(nav.get(), wayMembers);
                int gap = nav.get().gapFrom(from < 0 ? (n > 0 ? -1 : Integer.MAX_VALUE) : from, n);
                if (gap < 0) {
                    noGap(n);
                    return;
                }
                setCurrentTripWay(nav.get(), wayMembers, gap);
                target = currentWayIndex;
            } else {
                target = -1;
                int from = currentWayIndex < 0 ? (n > 0 ? 0 : wayMembers.size()) : currentWayIndex;
                for (int i = from + n; i > 0 && i < wayMembers.size(); i += n) {
                    if (!WayUtils.isTouchingOtherWay(wayMembers.get(i - 1).getWay(), wayMembers.get(i).getWay())) {
                        target = i;
                        break;
                    }
                }
                if (target < 0) {
                    noGap(n);
                    return;
                }
            }
            currentWayIndex = target;
            currentSegmentIndex = -1;
            currentLegIndex = -1;
            currentMember = Optional.of(wayMembers.get(target));
            showWayAt(relation, wayMembers, target);
        });
    }

    private static void noGap(int n) {
        new Notification(n > 0 ? I18n.tr("No gap further along the route") : I18n.tr("No gap before this way"))
            .setIcon(JOptionPane.INFORMATION_MESSAGE).setDuration(Notification.TIME_SHORT).show();
    }

    /** Returns the relation members of trip ways {@code from} to {@code to}. */
    private static List<RelationMember> membersOf(List<RelationMember> wayMembers, TripNavigator nav, int from, int to) {
        List<RelationMember> out = new ArrayList<>();
        if (from < 0) {
            return out;
        }
        int m = 0;
        for (int i = 0; i <= to && i < nav.trip().ways().size(); i++) {
            Way way = nav.trip().ways().get(i).way().way();
            while (m < wayMembers.size() && wayMembers.get(m).getWay() != way) {
                m++;
            }
            if (m >= wayMembers.size()) {
                break;
            }
            if (i >= from) {
                out.add(wayMembers.get(m));
            }
            m++;
        }
        return out;
    }

    public void goToPreviousWay() {
        goNWaysForward(-1);
    }

    public void goToNextWay() {
        goNWaysForward(1);
    }

    public void goToPreviousSegment() {
        goNSegmentsForward(-1);
    }

    public void goToNextSegment() {
        goNSegmentsForward(1);
    }

    private void goNWaysForward(final int n) {
        currentRelation.ifPresent(relation -> {
            final List<RelationMember> wayMembers = collectWayMembers(relation);
            if (wayMembers.isEmpty()) {
                return;
            }
            final int baseIndex = currentWayIndex >= 0 && currentWayIndex < wayMembers.size()
                ? currentWayIndex
                : currentMember.map(wayMembers::indexOf).orElse(0);
            final int targetIndex = baseIndex + n;
            if (targetIndex < 0 || targetIndex >= wayMembers.size()) {
                new Notification(I18n.tr("You reached the end of the route")).setIcon(JOptionPane.INFORMATION_MESSAGE).setDuration(Notification.TIME_SHORT).show();
            } else {
                currentWayIndex = targetIndex;
                currentSegmentIndex = -1;
                currentLegIndex = -1;
                currentMember = Optional.of(wayMembers.get(targetIndex));
                showWayAt(relation, wayMembers, targetIndex);
            }
        });
    }

    private void goNSegmentsForward(final int n) {
        currentRelation.ifPresent(relation -> {
            Optional<TripNavigator> nav = navigator(relation);
            if (nav.isPresent()) {
                goNBundleSegmentsForward(relation, nav.get(), n);
                return;
            }
            final List<RouteSegment> segments = extractSegments(relation);
            if (segments.isEmpty()) {
                return;
            }
            int baseIndex = currentSegmentIndex;
            if (baseIndex < 0 || baseIndex >= segments.size()) {
                if (currentWayIndex >= 0) {
                    final List<RelationMember> wayMembers = collectWayMembers(relation);
                    if (currentWayIndex < wayMembers.size()) {
                        Way activeWay = wayMembers.get(currentWayIndex).getWay();
                        for (int i = 0; i < segments.size(); i++) {
                            if (segments.get(i).ways().contains(activeWay)) {
                                baseIndex = i;
                                break;
                            }
                        }
                    }
                }
                if (baseIndex < 0) {
                    baseIndex = n > 0 ? -1 : 1;
                }
            }
            final int targetIndex = baseIndex + n;
            if (targetIndex < 0 || targetIndex >= segments.size()) {
                new Notification(I18n.tr("You reached the end of the route")).setIcon(JOptionPane.INFORMATION_MESSAGE).setDuration(Notification.TIME_SHORT).show();
            } else {
                currentSegmentIndex = targetIndex;
                RouteSegment seg = segments.get(targetIndex);
                Way firstWay = seg.ways().get(0);
                final List<RelationMember> wayMembers = collectWayMembers(relation);
                for (int i = 0; i < wayMembers.size(); i++) {
                    if (wayMembers.get(i).getWay().equals(firstWay)) {
                        currentWayIndex = i;
                        currentMember = Optional.of(wayMembers.get(i));
                        break;
                    }
                }
                Way prevLast = targetIndex > 0 ? segments.get(targetIndex - 1).ways().get(segments.get(targetIndex - 1).ways().size() - 1) : null;
                Way nextFirst = targetIndex < segments.size() - 1 ? segments.get(targetIndex + 1).ways().get(0) : null;
                RouteExplorerPanel.ConnectionType prevConn = prevLast == null
                    ? RouteExplorerPanel.ConnectionType.END
                    : (WayUtils.isTouchingOtherWay(firstWay, prevLast)
                        ? RouteExplorerPanel.ConnectionType.CONNECTED
                        : RouteExplorerPanel.ConnectionType.NOT_CONNECTED);
                Way lastWay = seg.ways().get(seg.ways().size() - 1);
                RouteExplorerPanel.ConnectionType nextConn = nextFirst == null
                    ? RouteExplorerPanel.ConnectionType.END
                    : (WayUtils.isTouchingOtherWay(lastWay, nextFirst)
                        ? RouteExplorerPanel.ConnectionType.CONNECTED
                        : RouteExplorerPanel.ConnectionType.NOT_CONNECTED);
                routingHelperPanel.onCurrentSegmentChange(relation, seg, prevConn, nextConn, targetIndex, segments.size());
            }
        });
    }

    /** Steps through the trip's stretches of {@link org.openstreetmap.josm.plugins.pt_assistant.network.BundleSegment}s. */
    private void goNBundleSegmentsForward(Relation relation, TripNavigator nav, int n) {
        List<TripNavigator.SegmentRun> runs = nav.runs();
        final List<RelationMember> wayMembers = collectWayMembers(relation);
        int base = currentSegmentIndex;
        if (base < 0 || base >= runs.size()) {
            int at = nav.runAt(currentTripWay(nav, wayMembers));
            base = at < 0 ? (n > 0 ? -1 : runs.size()) : at;
        }
        int target = base + n;
        if (target < 0 || target >= runs.size()) {
            endReached();
            return;
        }
        currentSegmentIndex = target;
        currentLegIndex = -1;
        TripNavigator.SegmentRun run = runs.get(target);
        setCurrentTripWay(nav, wayMembers, run.fromWay());
        boolean linkedBefore = run.fromWay() == 0 || nav.trip().ways().get(run.fromWay()).linkedToPrevious();
        boolean linkedAfter = run.toWay() + 1 >= nav.trip().ways().size()
            || nav.trip().ways().get(run.toWay() + 1).linkedToPrevious();
        routingHelperPanel.onBundleSegmentChange(relation, run,
            run.fromWay() == 0 ? RouteExplorerPanel.ConnectionType.END
                : linkedBefore ? RouteExplorerPanel.ConnectionType.CONNECTED : RouteExplorerPanel.ConnectionType.NOT_CONNECTED,
            run.toWay() + 1 >= nav.trip().ways().size() ? RouteExplorerPanel.ConnectionType.END
                : linkedAfter ? RouteExplorerPanel.ConnectionType.CONNECTED : RouteExplorerPanel.ConnectionType.NOT_CONNECTED,
            target, runs.size(), membersOf(wayMembers, nav, run.fromWay(), run.toWay()));
    }

    private void showWayAt(Relation relation, List<RelationMember> wayMembers, int targetIndex) {
        routingHelperPanel.onCurrentWayChange(
            relation,
            wayMembers.get(targetIndex),
            targetIndex <= 0 ? RouteExplorerPanel.ConnectionType.END : (
                WayUtils.isTouchingOtherWay(wayMembers.get(targetIndex).getWay(), wayMembers.get(targetIndex - 1).getWay())
                    ? RouteExplorerPanel.ConnectionType.CONNECTED
                    : RouteExplorerPanel.ConnectionType.NOT_CONNECTED
            ),
            targetIndex >= wayMembers.size() - 1 ? RouteExplorerPanel.ConnectionType.END : (
                WayUtils.isTouchingOtherWay(wayMembers.get(targetIndex).getWay(), wayMembers.get(targetIndex + 1).getWay())
                    ? RouteExplorerPanel.ConnectionType.CONNECTED
                    : RouteExplorerPanel.ConnectionType.NOT_CONNECTED
            ),
            targetIndex,
            wayMembers.size()
        );
    }

    static List<RelationMember> collectWayMembers(Relation relation) {
        List<RelationMember> result = new ArrayList<>();
        collectWayMembers(relation, new LinkedHashSet<>(), result);
        return result;
    }

    private static void collectWayMembers(Relation relation, Set<Relation> visited, List<RelationMember> out) {
        if (relation == null || relation.isIncomplete() || !visited.add(relation)) {
            return;
        }
        for (RelationMember rm : relation.getMembers()) {
            if (RouteUtils.isRouteWayMember(rm) && rm.getWay() != null && !rm.getWay().isIncomplete()) {
                out.add(rm);
            } else if (rm.isRelation() && !PTStop.isPTStop(rm) && rm.getRelation() != null) {
                collectWayMembers(rm.getRelation(), visited, out);
            }
        }
    }

    /**
     * Extracts ordered route segments for segment-to-segment navigation.
     * Composed sub-relations become individual segments; flat contiguous way runs are split at gaps
     * and (when no sub-relations are present) at stop positions.
     */
    static List<RouteSegment> extractSegments(Relation relation) {
        if (relation == null) {
            return List.of();
        }
        Set<Node> stopNodes = new LinkedHashSet<>();
        boolean hasSubRelations = false;
        for (RelationMember rm : relation.getMembers()) {
            if (PTStop.isPTStopPosition(rm) && rm.isNode() && rm.getNode() != null) {
                stopNodes.add(rm.getNode());
            } else if (rm.isRelation() && !PTStop.isPTStop(rm) && rm.getRelation() != null
                    && !collectWayMembers(rm.getRelation()).isEmpty()) {
                hasSubRelations = true;
            }
        }

        List<RouteSegment> segments = new ArrayList<>();
        List<Way> currentRun = new ArrayList<>();
        RelationMember runFirstMember = null;

        for (RelationMember rm : relation.getMembers()) {
            if (rm.isRelation() && !PTStop.isPTStop(rm) && rm.getRelation() != null) {
                List<Way> subWays = collectWayMembers(rm.getRelation()).stream()
                    .map(RelationMember::getWay)
                    .toList();
                if (!subWays.isEmpty()) {
                    if (!currentRun.isEmpty()) {
                        segments.add(new RouteSegment(runFirstMember, List.copyOf(currentRun)));
                        currentRun.clear();
                        runFirstMember = null;
                    }
                    segments.add(new RouteSegment(rm, subWays));
                }
            } else if (RouteUtils.isRouteWayMember(rm) && rm.getWay() != null && !rm.getWay().isIncomplete()) {
                Way way = rm.getWay();
                if (!currentRun.isEmpty()) {
                    Way prev = currentRun.get(currentRun.size() - 1);
                    boolean gap = !WayUtils.isTouchingOtherWay(prev, way);
                    boolean stopBoundary = !hasSubRelations && stopNodes.size() >= 2
                        && sharesStopEndpoint(prev, way, stopNodes);
                    if (gap || stopBoundary) {
                        segments.add(new RouteSegment(runFirstMember, List.copyOf(currentRun)));
                        currentRun.clear();
                        runFirstMember = null;
                    }
                }
                if (runFirstMember == null) {
                    runFirstMember = rm;
                }
                currentRun.add(way);
            }
        }
        if (!currentRun.isEmpty()) {
            segments.add(new RouteSegment(runFirstMember, List.copyOf(currentRun)));
        }
        return List.copyOf(segments);
    }

    private static boolean sharesStopEndpoint(Way prev, Way next, Set<Node> stopNodes) {
        Node pFirst = prev.firstNode();
        Node pLast = prev.lastNode();
        Node nFirst = next.firstNode();
        Node nLast = next.lastNode();
        return (stopNodes.contains(pFirst) && (pFirst.equals(nFirst) || pFirst.equals(nLast)))
            || (stopNodes.contains(pLast) && (pLast.equals(nFirst) || pLast.equals(nLast)));
    }

}
