// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.routeexplorer;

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
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.transportmode.ITransportMode;
import org.openstreetmap.josm.plugins.pt_assistant.utils.DialogUtils;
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

    @Override
    public void selectionChanged(final SelectionChangeEvent event) {
        final MapFrame mapframe = MainApplication.getMap();
        if (mapframe != null) {
            final Optional<Relation> singleRelationSelection = Optional.of(event.getSelection())
                .filter(selection -> selection.size() == 1)
                .map(selection -> selection.iterator().next())
                .map(selectedPrimitive -> selectedPrimitive instanceof Relation ? (Relation) selectedPrimitive : null)
                .filter(RouteUtils::isRoute);
            this.currentRelation = singleRelationSelection;
            this.currentMember = Optional.empty();
            this.currentWayIndex = -1;
            this.currentSegmentIndex = -1;
            this.activeTransportMode = currentRelation.flatMap(relation -> ITransportMode.TRANSPORT_MODES.stream().filter(it -> it.canBeUsedForRelation(relation)).findFirst());
            if (singleRelationSelection.isPresent()) {
                routingHelperPanel.onRelationChange(singleRelationSelection.get(), activeTransportMode);
                if (mapframe.getTopPanel(RouteExplorerPanel.class) == null) {
                    mapframe.addTopPanel(routingHelperPanel);
                }
            } else {
                mapframe.removeTopPanel(RouteExplorerPanel.class);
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
                        "The relations has {0} missing member. Would you like to download the missing member now?",
                        "The relations has {0} missing members. Would you like to download the missing members now?",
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
                new Thread(() -> {
                    try {
                        f.get();

                        // try again, now the missingMembersCount should be 0, so we should go to the else-branch this time
                        goToFirstWay();
                    } catch (CancellationException | InterruptedException | ExecutionException e) {
                        JOptionPane.showMessageDialog(
                            routingHelperPanel,
                            I18n.tr("The download of missing members has failed!"),
                            I18n.tr("Download failed"),
                            JOptionPane.ERROR_MESSAGE
                        );
                    }

                }).start();
            }
        } else {
            final List<RelationMember> wayMembers = currentRelation.map(RouteExplorer::collectWayMembers).orElse(Collections.emptyList());
            this.currentMember = wayMembers.stream().findFirst();
            this.currentWayIndex = wayMembers.isEmpty() ? -1 : 0;
            this.currentSegmentIndex = -1;
            if (wayMembers.isEmpty()) {
                JOptionPane.showMessageDialog(routingHelperPanel, "No way found to traverse", "Could not find a way to traverse", JOptionPane.ERROR_MESSAGE);
            } else {
                showWayAt(currentRelation.get(), wayMembers, 0);
            }
        }
    }

    public void goToPreviousGap() {
        JOptionPane.showMessageDialog(routingHelperPanel, "Not implemented yet", "Not implemented", JOptionPane.ERROR_MESSAGE);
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
                currentMember = Optional.of(wayMembers.get(targetIndex));
                showWayAt(relation, wayMembers, targetIndex);
            }
        });
    }

    private void goNSegmentsForward(final int n) {
        currentRelation.ifPresent(relation -> {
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

    public void goToNextGap() {
        JOptionPane.showMessageDialog(routingHelperPanel, "Not implemented yet", "Not implemented", JOptionPane.ERROR_MESSAGE);
    }
}
