// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import org.openstreetmap.josm.actions.AutoScaleAction;
import org.openstreetmap.josm.actions.relation.DownloadSelectedIncompleteMembersAction;
import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DefaultNameFormatter;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.dialogs.relation.DownloadRelationMemberTask;
import org.openstreetmap.josm.gui.dialogs.relation.RelationEditor;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPluginPreferences;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.Route;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.StopCall;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.WayOccurrence;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxGuide;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel.ChoiceOption;
import org.openstreetmap.josm.plugins.pt_assistant.utils.NotificationUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.validation.GpxItineraryChecker;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.Utils;

/** Offers a separate review of related bus routes after a routing repair. */
final class RelatedBusRouteChecks {
    private static final double MAX_PLATFORM_OFFSET_METRES = 50;

    private final OsmDataLayer layer;
    private final Relation activeRoute;
    /** The ways that were added or changed in this run. */
    private final Collection<Way> mendedWays;
    /** The ways of the route around which other routes are compared with it. */
    private final Collection<Way> comparedWays;
    /** Saves what the relation editor has not saved yet: it must not have changes when the route is changed here. */
    private final Runnable saveEditor;
    private final HelperJournal journal;
    /** The comparisons that the mapper has answered. */
    private final Set<Comparison> answered = new HashSet<>();

    RelatedBusRouteChecks(OsmDataLayer layer, Relation activeRoute, Collection<Way> mendedWays,
            Collection<Way> comparedWays, Runnable saveEditor, HelperJournal journal) {
        this.layer = layer;
        this.activeRoute = activeRoute;
        this.mendedWays = mendedWays;
        this.comparedWays = comparedWays;
        this.saveEditor = saveEditor;
        this.journal = journal;
    }

    /** Called on the event dispatch thread after the routing assistant has released its controls. */
    void offer() {
        if (layer == null || activeRoute == null || activeRoute.getDataSet() == null) {
            return;
        }
        List<Relation> incompleteRoutes = candidateRoutesWithIncompleteMembers(activeRoute, mendedWays);
        if (incompleteRoutes.isEmpty()) {
            showIssuesDialog();
            return;
        }
        Collection<OsmPrimitive> missingMembers = Utils.filteredCollection(
                DownloadSelectedIncompleteMembersAction.buildSetOfIncompleteMembers(new ArrayList<>(incompleteRoutes)),
                OsmPrimitive.class);
        if (missingMembers.isEmpty()) {
            showIssuesDialog();
            return;
        }
        Future<?> future = MainApplication.worker
                .submit(new DownloadRelationMemberTask(incompleteRoutes, missingMembers, layer));
        MainApplication.worker.submit(() -> {
            try {
                NotificationUtils.downloadWithNotifications(future, tr("Related bus routes"));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (ExecutionException e) {
                Logging.error(e);
            }
            SwingUtilities.invokeLater(() -> {
                if (MainApplication.getLayerManager().getEditDataSet() == activeRoute.getDataSet()) {
                    showIssuesDialog();
                }
            });
        });
    }

    static List<Relation> candidateRoutesWithIncompleteMembers(Relation activeRoute, Collection<Way> mendedWays) {
        if (activeRoute == null || activeRoute.getDataSet() == null || mendedWays.isEmpty()
                || !RouteUtils.isBusRoute(activeRoute)) {
            return new ArrayList<>();
        }
        Set<OsmPrimitive> activePrimitives = new LinkedHashSet<>(mendedWays);
        for (RelationMember member : activeRoute.getMembers()) {
            if (PTStop.isPTStop(member)) {
                OsmPrimitive stop = member.getMember();
                activePrimitives.add(stop);
                for (OsmPrimitive parent : stop.getReferrers(true)) {
                    if (parent instanceof Relation r && StopUtils.isStopArea(r)) {
                        for (RelationMember areaMember : r.getMembers()) {
                            activePrimitives.add(areaMember.getMember());
                        }
                    }
                }
            }
        }
        List<Relation> incomplete = new ArrayList<>();
        for (Relation candidate : activeRoute.getDataSet().getRelations()) {
            if (candidate.equals(activeRoute) || !candidate.isUsable() || !candidate.hasTag("type", "route")
                    || !RouteUtils.isBusRoute(candidate) || (!candidate.isIncomplete() && !candidate.hasIncompleteMembers())) {
                continue;
            }
            boolean related = candidate.getMembers().stream()
                    .anyMatch(member -> activePrimitives.contains(member.getMember()));
            if (related) {
                incomplete.add(candidate);
            }
        }
        return incomplete;
    }

    private void showIssuesDialog() {
        List<Comparison> comparisons = Comparison.of(activeRoute, findAlternatives(activeRoute, comparedWays)).stream()
                .filter(comparison -> !answered.contains(comparison)).toList();
        List<Issue> issues = findGaps(activeRoute, comparedWays);
        Set<Relation> repairable = issues.stream().map(issue -> issue.route).collect(Collectors.toSet());
        List<Issue> sameGaps = findSameGaps(activeRoute, mendedWays);
        sameGaps.stream().filter(issue -> repairable.add(issue.route)).forEach(issues::add);
        findIssues(activeRoute, mendedWays).stream().filter(issue -> !issue.gap || !repairable.contains(issue.route))
                .forEach(issues::add);
        issues.sort(Comparator.comparing(Issue::toString));
        List<Object> rows = new ArrayList<>();
        if (sameGaps.size() > 1) {
            rows.add(new AllSameGaps(sameGaps));
        }
        rows.addAll(comparisons);
        rows.addAll(issues);
        if (rows.isEmpty()) {
            return;
        }
        Object choice = JOptionPane.showInputDialog(MainApplication.getMainFrame(),
                tr("Other routes differ from this one, or have a gap or a wrong direction where this one is all right. "
                    + "Select one to compare or repair."),
                tr("Review related bus routes"), JOptionPane.QUESTION_MESSAGE, null, rows.toArray(), rows.get(0));
        if (choice instanceof Comparison comparison) {
            compare(comparison);
        } else if (choice instanceof AllSameGaps all) {
            UndoRedoHandler.getInstance().add(all.command());
            // what is left to review
            SwingUtilities.invokeLater(this::showIssuesDialog);
        } else if (choice instanceof Issue issue) {
            Optional<Command> replacement = issue.createReplacementCommand();
            if (replacement.isPresent()) {
                String applyOption = tr("Apply repaired segment");
                String editOption = tr("Open relation editor");
                String cancelOption = tr("Cancel");
                int action = JOptionPane.showOptionDialog(MainApplication.getMainFrame(),
                        trn("Replace {0} way in {1} with the repaired segment?",
                                "Replace {0} ways in {1} with the repaired segment?", issue.ways.size(),
                                issue.ways.size(), issue.route.getDisplayName(DefaultNameFormatter.getInstance()))
                            + "\n" + trn("The repaired segment has {0} way.", "The repaired segment has {0} ways.",
                                issue.replacementWays.size(), issue.replacementWays.size())
                            + "\n" + tr("Or open its relation editor instead."),
                        tr("Apply repaired segment"), JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null,
                        new Object[] { applyOption, editOption, cancelOption }, applyOption);
                if (action == 0) {
                    UndoRedoHandler.getInstance().add(replacement.get());
                    openEditorAndZoom(layer, issue.route, issue.replacementWays);
                } else if (action == 1) {
                    openEditorAndZoom(layer, issue.route, issue.ways);
                }
            } else {
                openEditorAndZoom(layer, issue.route, issue.ways);
            }
        }
    }

    /** Shows the ways of this route and of the others next to each other on the map, and lets the mapper choose. */
    private void compare(Comparison comparison) {
        List<TrackEntry> tracks = GpxItineraryChecker.collectLoadedGpxTracks();
        List<LegSolutions.Solution> solutions = comparison.solutions();
        boolean numeric = PTAssistantPluginPreferences.NUMERICAL_OPTIONS.get();
        List<ChoiceOption> actions = new ArrayList<>();
        List<Command> forOthers = comparison.commandsForOthers(tracks);
        if (!forOthers.isEmpty()) {
            actions.add(new ChoiceOption(numeric ? '6' : 'O', trn("Put the ways of this route in the other route",
                    "Put the ways of this route in {0} other routes", forOthers.size(), forOthers.size()), null, () -> {
                        UndoRedoHandler.getInstance().add(new SequenceCommand(
                            tr("Take the ways between {0} and {1} from another route", comparison.from(), comparison.to()),
                            forOthers));
                        next(comparison);
                    }));
        }
        SolutionComparison.show(activeRoute, tr("Which way does this route go from {0} to {1}?", comparison.from(),
                comparison.to()), solutions.stream().map(LegSolutions.Solution::ways).toList(),
                LegSolutions.labels(activeRoute, solutions, tr("This route now"), tracks), actions,
                new ChoiceOption('\u238B', tr("Close"), null, this::showLog), null, chosen -> {
                    for (int i = 1; i < solutions.size(); i++) {
                        if (i != chosen) {
                            LegSolutions.reject(activeRoute, solutions.get(i).ways());
                        }
                    }
                    if (chosen > 0) {
                        LegSolutions.reject(activeRoute, solutions.get(0).ways());
                        saveEditor.run();
                        Optional<Command> command = comparison.commandForThisRoute(solutions.get(chosen));
                        if (command.isEmpty()) {
                            openEditorAndZoom(layer, activeRoute, comparison.own());
                            return;
                        }
                        UndoRedoHandler.getInstance().add(command.get());
                    }
                    DifferingRoutes.open(DifferingRoutes.without(solutions, chosen, comparison.own()));
                    next(comparison);
                });
    }

    private void next(Comparison comparison) {
        answered.add(comparison);
        showLog();
        SwingUtilities.invokeLater(this::showIssuesDialog);
    }

    /** Puts what the helper did back on the map, where the comparison was shown in its place. */
    private void showLog() {
        if (journal.verbosity() != HelperJournal.Verbosity.OFF && !journal.entries().isEmpty()) {
            RoutingHelperChoicePanel.showLogOnly(journal);
        }
    }

    private static void openEditorAndZoom(OsmDataLayer layer, Relation route, List<Way> focusWays) {
        if (!focusWays.isEmpty()) {
            if (layer.data != null) {
                layer.data.setSelected(focusWays);
            }
            AutoScaleAction.zoomTo(focusWays);
        }
        RelationEditor.getEditor(layer, route, route.getMembersFor(focusWays)).setVisible(true);
    }

    static List<Issue> findAlternatives(Relation activeRoute, Collection<Way> mendedWays) {
        return findAlternatives(activeRoute, mendedWays, GpxItineraryChecker.collectLoadedGpxTracks());
    }

    static List<Issue> findAlternatives(Relation activeRoute, Collection<Way> mendedWays, List<TrackEntry> tracks) {
        List<Issue> alternatives = new ArrayList<>();
        if (activeRoute.getDataSet() == null || mendedWays.isEmpty() || !RouteUtils.isBusRoute(activeRoute)) {
            return alternatives;
        }
        forSharedSpans(activeRoute, mendedWays, (route, other, span) -> {
            List<Way> different = other.findDifferentPath(span);
            if (!different.isEmpty() && !sameButForTheEnds(different, span.ways)
                    && !LegSolutions.rejected(activeRoute, different)) {
                Issue alternative = trimmedAlternative(route, different, span.ways, span.from.name(), span.to.name());
                alternative.span = span.ways;
                alternative.otherSpan = different;
                // each of the two can be right for its own route
                if (!contradictsGpx(alternative, tracks) || !contradictsGpx(alternative.reversed(activeRoute), tracks)) {
                    alternatives.add(alternative);
                }
            }
        });
        return alternatives;
    }

    /** What to do with a stretch between two stops that the active route has in common with another route. */
    private interface SpanVisitor {
        void visit(Relation route, RoutePath other, StopSpan span);
    }

    private static void forSharedSpans(Relation activeRoute, Collection<Way> around, SpanVisitor visitor) {
        ComposedBusRoutes model = ComposedBusRoutes.forDataSet(activeRoute.getDataSet());
        Route active = model.routes().stream().filter(route -> route.relation().equals(activeRoute)).findFirst().orElse(null);
        if (active == null) {
            return;
        }
        Set<Way> ways = new LinkedHashSet<>(around);
        RoutePath activePath = new RoutePath(active);
        Set<OsmPrimitive> stops = activePath.stops.stream().flatMap(stop -> stop.identity.stream()).collect(Collectors.toSet());
        for (Route route : model.routes()) {
            // finding where the stops lie takes time: only for routes with a stop of this one
            if (route != active && route.stops().stream().anyMatch(call -> isOneOf(call, stops))) {
                RoutePath other = new RoutePath(route);
                for (StopSpan span : activePath.sharedSpans(other, ways)) {
                    visitor.visit(route.relation(), other, span);
                }
            }
        }
    }

    private static boolean isOneOf(StopCall call, Set<OsmPrimitive> stops) {
        OsmPrimitive member = call.member().getMember();
        return stops.contains(member) || (call.node() != null && stops.contains(call.node()))
            || member.getReferrers().stream().anyMatch(stops::contains)
            || (call.node() != null && call.node().getReferrers().stream().anyMatch(stops::contains));
    }

    /** Finds the other routes that have a gap between two stops where the active route is connected. */
    static List<Issue> findGaps(Relation activeRoute, Collection<Way> around) {
        return findGaps(activeRoute, around, GpxItineraryChecker.collectLoadedGpxTracks());
    }

    static List<Issue> findGaps(Relation activeRoute, Collection<Way> around, List<TrackEntry> tracks) {
        List<Issue> gaps = new ArrayList<>();
        if (activeRoute.getDataSet() == null || around.isEmpty() || !RouteUtils.isBusRoute(activeRoute)) {
            return gaps;
        }
        forSharedSpans(activeRoute, around, (route, other, span) -> {
            Gap broken = other.findGap(span);
            if (broken != null) {
                Issue issue = trimmedAlternative(route, broken.ways(), broken.repaired(), span.from.name(), span.to.name());
                Issue gap = new Issue(route, issue.ways, issue.replacementWays, issue.from, issue.to, true);
                GpxGuide guide = tracks.isEmpty() ? null : GpxGuide.forRelation(route, tracks);
                if (guide == null || guide.followsPath(gap.replacementWays)) {
                    gaps.add(gap);
                }
            }
        });
        return gaps;
    }

    /** The gaps that were just closed in the active route and that other routes have as well, to be closed at once. */
    record AllSameGaps(List<Issue> gaps) {
        /** Returns the command that closes them all, in one step to undo. */
        Command command() {
            return new SequenceCommand(toString(), gaps.stream().map(Issue::createReplacementCommand)
                .flatMap(Optional::stream).toList());
        }

        @Override
        public String toString() {
            return trn("Close the same gap in {0} other route", "Close the same gap in {0} other routes", gaps.size(),
                gaps.size());
        }
    }

    /**
     * Finds the other routes that go from one way straight to another that it does not touch, where the active route
     * goes over repaired ways, and only those, in between. The routes need not have a stop in common there: on a motorway they often do
     * not.
     *
     * @param activeRoute the route that was repaired
     * @param repaired its ways that were added or changed
     * @return for each such route its gap, with the ways that close it
     */
    static List<Issue> findSameGaps(Relation activeRoute, Collection<Way> repaired) {
        return findSameGaps(activeRoute, repaired, GpxItineraryChecker.collectLoadedGpxTracks());
    }

    static List<Issue> findSameGaps(Relation activeRoute, Collection<Way> repaired, List<TrackEntry> tracks) {
        List<Issue> gaps = new ArrayList<>();
        if (activeRoute.getDataSet() == null || repaired.isEmpty() || !RouteUtils.isBusRoute(activeRoute)) {
            return gaps;
        }
        List<WayOccurrence> path = ComposedBusRoutes.build(List.of(activeRoute)).routes().stream()
            .flatMap(route -> route.path().stream()).flatMap(entry -> entry.ways().stream()).toList();
        Set<Way> repairedWays = new HashSet<>(repaired);
        Set<Way> pathWays = path.stream().map(WayOccurrence::way).collect(Collectors.toCollection(LinkedHashSet::new));
        for (Relation route : new LinkedHashSet<>(Way.getParentRelations(pathWays))) {
            if (route.equals(activeRoute) || !route.isUsable() || !route.hasTag("type", "route")
                    || !RouteUtils.isBusRoute(route)) {
                continue;
            }
            List<RelationMember> members = route.getMembers();
            for (int index = 0; index + 1 < members.size(); index++) {
                Issue gap = sameGapAt(route, members, index, path, repairedWays);
                if (gap == null || gap.createReplacementCommand().isEmpty()) {
                    continue;
                }
                GpxGuide guide = tracks.isEmpty() ? null : GpxGuide.forRelation(route, tracks);
                if (guide == null || guide.followsPath(gap.replacementWays)) {
                    gaps.add(gap);
                    break;
                }
            }
        }
        gaps.sort(Comparator.comparing(Issue::toString));
        return gaps;
    }

    /** Returns the gap after this member if the path goes from its way to the next one over repaired ways only; else null. */
    private static Issue sameGapAt(Relation route, List<RelationMember> members, int index, List<WayOccurrence> path,
            Set<Way> repaired) {
        if (!isRouteWay(members.get(index)) || !isRouteWay(members.get(index + 1))) {
            return null;
        }
        Way before = members.get(index).getWay();
        Way after = members.get(index + 1).getWay();
        if (before.equals(after) || touch(before, after)) {
            return null;
        }
        List<Way> closed = null;
        for (int start = 0; start < path.size(); start++) {
            if (!path.get(start).way().equals(before)) {
                continue;
            }
            List<Way> ways = new ArrayList<>(List.of(before));
            for (int k = start + 1; k < path.size() && path.get(k - 1).connectsTo(path.get(k)); k++) {
                WayOccurrence next = path.get(k);
                ways.add(next.way());
                if (next.way().equals(after)) {
                    if (sameDirection(adjacentWay(members, index, -1), path.get(start), true)
                            && sameDirection(adjacentWay(members, index + 1, 1), next, false)) {
                        if (closed != null && !closed.equals(ways)) {
                            // the repaired route goes there in two ways: which one is meant is not clear
                            return null;
                        }
                        closed = ways;
                    }
                    break;
                }
                if (!repaired.contains(next.way())) {
                    // more is missing than was repaired
                    break;
                }
            }
        }
        return closed == null ? null : Issue.sameGap(route, List.of(before, after), closed);
    }

    /**
     * Returns whether a route that comes from this neighbour, or goes on to it, takes the way in the direction of the
     * occurrence.
     *
     * @param before whether the neighbour is the way before it, rather than the one after it
     * @return false only if the neighbour shows that the route goes the other way
     */
    private static boolean sameDirection(Way neighbor, WayOccurrence occurrence, boolean before) {
        Node shared = sharedEndpoint(occurrence.way(), neighbor);
        List<Node> nodes = occurrence.nodes();
        return shared == null || nodes.isEmpty() || !shared.equals(nodes.get(before ? nodes.size() - 1 : 0));
    }

    private static boolean isRouteWay(RelationMember member) {
        return member.isWay() && !PTStop.isPTStop(member) && member.getWay().isUsable() && member.getWay().getNodesCount() > 1;
    }

    private static boolean touch(Way a, Way b) {
        return touches(b, a.firstNode()) || touches(b, a.lastNode()) || touches(a, b.firstNode()) || touches(a, b.lastNode());
    }

    /**
     * Whether the GPX track of the other route shows that it needs no repair: its current ways follow the
     * track and the repaired ones do not (it takes a shortcut that skips the stops of the repaired route).
     */
    static boolean contradictsGpx(Issue alternative, List<TrackEntry> tracks) {
        if (tracks.isEmpty() || alternative.replacementWays.isEmpty()) {
            return false;
        }
        GpxGuide guide = GpxGuide.forRelation(alternative.route, tracks);
        return guide != null && guide.followsPath(alternative.ways) && !guide.followsPath(alternative.replacementWays);
    }

    /**
     * Returns whether one path is the other with more ways before or after it. Both go the same way then: the stop
     * at that end is only found on another way, as at a terminus where one route arrives over the way before the
     * stop and the other starts at the stop.
     */
    static boolean sameButForTheEnds(List<Way> a, List<Way> b) {
        List<Way> longer = a.size() >= b.size() ? a : b;
        List<Way> shorter = longer == a ? b : a;
        int extra = longer.size() - shorter.size();
        return extra > 0 && (longer.subList(0, shorter.size()).equals(shorter)
            || longer.subList(extra, longer.size()).equals(shorter));
    }

    private static Issue trimmedAlternative(Relation route, List<Way> different, List<Way> repairedWays,
            String from, String to) {
        int prefix = 0;
        int minSize = Math.min(different.size(), repairedWays.size());
        while (prefix < minSize && different.get(prefix).equals(repairedWays.get(prefix))) {
            prefix++;
        }
        int suffix = 0;
        while (prefix + suffix < minSize
                && different.get(different.size() - 1 - suffix).equals(repairedWays.get(repairedWays.size() - 1 - suffix))) {
            suffix++;
        }
        if (prefix + suffix == different.size() || prefix + suffix == repairedWays.size()) {
            if (prefix > 0) {
                prefix--;
            } else if (suffix > 0) {
                suffix--;
            }
        }
        List<Way> oldSlice = different.subList(prefix, different.size() - suffix);
        List<Way> newSlice = repairedWays.subList(prefix, repairedWays.size() - suffix);
        return new Issue(route, oldSlice, newSlice, from, to);
    }

    static List<Issue> findIssues(Relation activeRoute, Collection<Way> mendedWays) {
        Map<Relation, Issue> found = new LinkedHashMap<>();
        if (!RouteUtils.isBusRoute(activeRoute)) {
            return new ArrayList<>();
        }
        for (Way way : mendedWays) {
            if (!way.isUsable() || way.isClosed() || way.getNodesCount() < 2
                    || RouteUtils.isOnewayForPublicTransport(way) == 0) {
                continue;
            }
            for (Relation route : Way.getParentRelations(List.of(way))) {
                if (route.equals(activeRoute) || !route.isUsable() || !route.hasTag("type", "route")
                        || !RouteUtils.isBusRoute(route)) {
                    continue;
                }
                List<RelationMember> members = route.getMembers();
                for (int index = 0; index < members.size(); index++) {
                    if (!members.get(index).refersTo(way)) {
                        continue;
                    }
                    Issue issue = checkOccurrence(route, way, members, index);
                    if (issue != null && (!found.containsKey(route) || !issue.gap)) {
                        found.put(route, issue);
                    }
                }
            }
        }
        return new ArrayList<>(found.values());
    }

    private static Issue checkOccurrence(Relation route, Way way, List<RelationMember> members, int index) {
        Way previous = adjacentWay(members, index, -1);
        Way next = adjacentWay(members, index, 1);
        Node entry = sharedEndpoint(way, previous);
        Node exit = sharedEndpoint(way, next);
        if ((previous != null && entry == null && !touchesBothEnds(way, previous))
                || (next != null && exit == null && !touchesBothEnds(way, next))
                || (entry != null && entry.equals(exit))) {
            return new Issue(route, way, true);
        }
        if (entry == null && exit != null) {
            entry = exit.equals(way.firstNode()) ? way.lastNode() : way.firstNode();
        }
        return entry != null && !PublicTransportMendRelationAction.checkOneWaySatisfiability(route, way, entry)
                ? new Issue(route, way, false) : null;
    }

    private static Way adjacentWay(List<RelationMember> members, int index, int step) {
        for (int i = index + step; i >= 0 && i < members.size(); i += step) {
            RelationMember member = members.get(i);
            if (PTStop.isPTStop(member)) {
                continue;
            }
            return member.isWay() && member.getWay().isUsable() ? member.getWay() : null;
        }
        return null;
    }

    private static Node sharedEndpoint(Way way, Way neighbor) {
        if (neighbor == null) {
            return null;
        }
        boolean first = touches(neighbor, way.firstNode());
        boolean last = touches(neighbor, way.lastNode());
        return first == last ? null : first ? way.firstNode() : way.lastNode();
    }

    private static boolean touchesBothEnds(Way way, Way neighbor) {
        return touches(neighbor, way.firstNode()) && touches(neighbor, way.lastNode());
    }

    private static boolean touches(Way neighbor, Node node) {
        return neighbor.isClosed() ? neighbor.containsNode(node) : neighbor.isFirstLastNode(node);
    }

    private static final class RoutePath {
        private final List<WayOccurrence> occurrences;
        private final List<LocatedStop> stops = new ArrayList<>();

        RoutePath(Route route) {
            occurrences = route.path().stream().flatMap(entry -> entry.ways().stream()).collect(Collectors.toList());
            Map<Integer, Integer> wayPositions = new HashMap<>();
            for (int i = 0; i < occurrences.size(); i++) {
                wayPositions.put(occurrences.get(i).memberIndex(), i);
            }
            for (StopCall call : route.stops()) {
                LocatedStop located = call.node() == null
                        ? locatePlatform(call)
                        : new LocatedStop(call, wayPositions.get(call.wayMemberIndex()), call.nodeIndex());
                if (located == null) {
                    continue;
                }
                LocatedStop previous = stops.isEmpty() ? null : stops.get(stops.size() - 1);
                if (previous != null && previous.wayIndex == located.wayIndex && previous.offset == located.offset) {
                    previous.addIdentity(call);
                } else {
                    stops.add(located);
                }
            }
        }

        private LocatedStop locatePlatform(StopCall call) {
            OsmPrimitive platform = call.member().getMember();
            if (!PTStop.isPTPlatform(call.member()) || !platform.isUsable() || !platform.getBBox().isValid()) {
                return null;
            }
            LatLon point = platform.getBBox().getCenter();
            LocatedStop nearest = null;
            double bestDistance = MAX_PLATFORM_OFFSET_METRES;
            boolean ambiguous = false;
            for (int wayIndex = 0; wayIndex < occurrences.size(); wayIndex++) {
                List<Node> nodes = occurrences.get(wayIndex).nodes();
                for (int index = 1; index < nodes.size(); index++) {
                    Node start = nodes.get(index - 1);
                    Node end = nodes.get(index);
                    if (!start.isLatLonKnown() || !end.isLatLonKnown()) {
                        continue;
                    }
                    double fraction = nearestFraction(point, start, end);
                    LatLon projected = new LatLon(start.lat() + fraction * (end.lat() - start.lat()),
                            start.lon() + fraction * (end.lon() - start.lon()));
                    double distance = point.greatCircleDistance(projected);
                    double offset = index - 1 + fraction;
                    if (distance + 0.001 < bestDistance) {
                        nearest = new LocatedStop(call, wayIndex, offset);
                        bestDistance = distance;
                        ambiguous = false;
                    } else if (nearest != null && Math.abs(distance - bestDistance) <= 0.001
                            && !sameLocation(nearest, wayIndex, offset)) {
                        ambiguous = true;
                    }
                }
            }
            return ambiguous ? null : nearest;
        }

        private boolean sameLocation(LocatedStop existing, int wayIndex, double offset) {
            if (existing.wayIndex == wayIndex) {
                return existing.offset == offset;
            }
            List<Node> earlier = occurrences.get(existing.wayIndex).nodes();
            return existing.wayIndex + 1 == wayIndex && existing.offset == earlier.size() - 1 && offset == 0
                    && earlier.get(earlier.size() - 1).equals(occurrences.get(wayIndex).nodes().get(0));
        }

        private static double nearestFraction(LatLon point, Node start, Node end) {
            double scale = Math.cos(Math.toRadians(point.lat()));
            double dx = (end.lon() - start.lon()) * scale;
            double dy = end.lat() - start.lat();
            double lengthSquared = dx * dx + dy * dy;
            if (lengthSquared == 0) {
                return 0;
            }
            double projection = ((point.lon() - start.lon()) * scale * dx + (point.lat() - start.lat()) * dy)
                    / lengthSquared;
            return Math.max(0, Math.min(1, projection));
        }

        List<Way> waysBetween(LocatedStop from, LocatedStop to) {
            List<Way> ways = new ArrayList<>();
            WayOccurrence previous = null;
            for (int i = from.wayIndex; i <= to.wayIndex; i++) {
                WayOccurrence current = occurrences.get(i);
                List<Node> nodes = current.nodes();
                if (nodes.size() < 2 || (previous != null && (previous.memberIndex() + 1 != current.memberIndex()
                        || !previous.nodes().get(previous.nodes().size() - 1).equals(nodes.get(0))))) {
                    return List.of();
                }
                double start = i == from.wayIndex ? from.offset : 0;
                double end = i == to.wayIndex ? to.offset : nodes.size() - 1;
                if (start < end) {
                    ways.add(current.way());
                }
                previous = current;
            }
            return ways;
        }

        List<StopSpan> sharedSpans(RoutePath other, Set<Way> repaired) {
            Set<OsmPrimitive> otherStops = new LinkedHashSet<>();
            other.stops.forEach(stop -> otherStops.addAll(stop.identity));
            List<StopSpan> spans = new ArrayList<>();
            LocatedStop from = null;
            for (LocatedStop to : stops) {
                if (to.identity.stream().noneMatch(otherStops::contains)) {
                    // a stop the other route does not serve: it need not pass there, so its own way from the
                    // stop before to the stop after is no fault
                    from = null;
                    continue;
                }
                if (from != null && !from.matches(to)) {
                    List<Way> ways = waysBetween(from, to);
                    if (ways.stream().anyMatch(repaired::contains)) {
                        spans.add(new StopSpan(from, to, ways));
                    }
                }
                from = to;
            }
            return spans;
        }

        /** Returns the gap between the two stops if this route passes there once and does not join up; else null. */
        Gap findGap(StopSpan span) {
            List<LocatedStop> allFrom = stops.stream().filter(stop -> stop.matches(span.from)).toList();
            List<LocatedStop> allTo = stops.stream().filter(stop -> stop.matches(span.to)).toList();
            if (allFrom.size() != 1 || allTo.size() != 1) {
                return null;
            }
            LocatedStop from = allFrom.get(0);
            LocatedStop to = allTo.get(0);
            if (stops.indexOf(to) != stops.indexOf(from) + 1 || from.wayIndex >= to.wayIndex
                    || !waysBetween(from, to).isEmpty()) {
                return null;
            }
            List<Way> ways = occurrences.subList(from.wayIndex, to.wayIndex + 1).stream().map(WayOccurrence::way).toList();
            List<Way> repaired = new ArrayList<>(span.ways);
            // a stop at a junction can be on the way before it, or on the way after it: such a way stays
            if (from.offset == occurrences.get(from.wayIndex).nodes().size() - 1 && !ways.get(0).equals(repaired.get(0))) {
                repaired.add(0, ways.get(0));
            }
            Way last = ways.get(ways.size() - 1);
            if (to.offset == 0 && !last.equals(repaired.get(repaired.size() - 1))) {
                repaired.add(last);
            }
            return new Gap(ways, repaired);
        }

        List<Way> findDifferentPath(StopSpan span) {
            List<LocatedStop> origins = new ArrayList<>();
            List<Way> result = List.of();
            for (LocatedStop stop : stops) {
                if (stop.matches(span.to)) {
                    for (LocatedStop from : origins) {
                        List<Way> path = waysBetween(from, stop);
                        // A second plausible traversal of the pair makes the comparison ambiguous.
                        if (!path.isEmpty()) {
                            if (!result.isEmpty() || path.equals(span.ways)) {
                                return List.of();
                            }
                            result = path;
                        }
                    }
                    origins.clear();
                } else if (!stop.matches(span.from)) {
                    origins.clear();
                }
                if (stop.matches(span.from)) {
                    origins.add(stop);
                }
            }
            return result;
        }
    }

    /**
     * The ways of the active route between two stops, and the other ways that other routes take there.
     *
     * @param route the active route
     * @param own its ways between the two stops
     * @param others by path, the routes that take it, each with what to replace
     */
    record Comparison(Relation route, String from, String to, List<Way> own, Map<List<Way>, List<Issue>> others) {

        static List<Comparison> of(Relation route, List<Issue> alternatives) {
            Map<List<Object>, Comparison> out = new LinkedHashMap<>();
            for (Issue issue : alternatives) {
                Comparison comparison = out.computeIfAbsent(List.of(issue.from, issue.to, issue.span),
                    key -> new Comparison(route, issue.from, issue.to, issue.span, new LinkedHashMap<>()));
                if (comparison.others.containsKey(issue.otherSpan) || comparison.others.size() < SolutionComparison.MOST - 1) {
                    comparison.others.computeIfAbsent(issue.otherSpan, key -> new ArrayList<>()).add(issue);
                }
            }
            return List.copyOf(out.values());
        }

        /** Returns all there is to choose from: first the ways of the active route. */
        List<LegSolutions.Solution> solutions() {
            List<LegSolutions.Solution> out = new ArrayList<>();
            out.add(new LegSolutions.Solution(own, List.of()));
            others.forEach((ways, issues) -> out.add(new LegSolutions.Solution(ways,
                issues.stream().map(issue -> issue.route).toList())));
            return out;
        }

        /** Returns the command that gives the active route these ways; empty if it is not clear where they go. */
        Optional<Command> commandForThisRoute(LegSolutions.Solution solution) {
            return others.get(solution.ways()).get(0).reversed(route).createReplacementCommand();
        }

        /** Returns the commands that give the other routes the ways of this one, except where their track is against it. */
        List<Command> commandsForOthers(List<TrackEntry> tracks) {
            return others.values().stream().flatMap(List::stream).filter(issue -> !contradictsGpx(issue, tracks))
                .map(Issue::createReplacementCommand).flatMap(Optional::stream).toList();
        }

        @Override
        public String toString() {
            return tr("Compare from {0} to {1}: {2} goes another way", from, to, LegSolutions.lines(others.values().stream()
                .flatMap(List::stream).map(issue -> issue.route).toList()));
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Comparison c && c.from.equals(from) && c.to.equals(to) && c.own.equals(own);
        }

        @Override
        public int hashCode() {
            return own.hashCode();
        }
    }

    private static final class LocatedStop {
        private final StopCall call;
        private final int wayIndex;
        private final double offset;
        private final Set<OsmPrimitive> identity = new LinkedHashSet<>();

        LocatedStop(StopCall call, int wayIndex, double offset) {
            this.call = call;
            this.wayIndex = wayIndex;
            this.offset = offset;
            addIdentity(call);
        }

        void addIdentity(StopCall member) {
            addIdentity(member.member().getMember());
            if (member.node() != null) {
                addIdentity(member.node());
            }
        }

        private void addIdentity(OsmPrimitive primitive) {
            identity.add(primitive);
            for (Relation area : OsmPrimitive.getParentRelations(List.of(primitive))) {
                if (StopUtils.isStopArea(area)) {
                    identity.add(area);
                }
            }
        }

        boolean matches(LocatedStop other) {
            return identity.stream().anyMatch(other.identity::contains);
        }

        String name() {
            String name = identity.stream().map(OsmPrimitive::getName).filter(value -> value != null && !value.isEmpty())
                    .findFirst().orElse(null);
            return name != null ? name : call.member().getMember().getDisplayName(DefaultNameFormatter.getInstance());
        }
    }

    /**
     * A gap in a route between two stops.
     *
     * @param ways the ways the route lists there, which do not join up
     * @param repaired the ways that take their place
     */
    private record Gap(List<Way> ways, List<Way> repaired) {
    }

    private static final class StopSpan {
        private final LocatedStop from;
        private final LocatedStop to;
        private final List<Way> ways;

        StopSpan(LocatedStop from, LocatedStop to, List<Way> ways) {
            this.from = from;
            this.to = to;
            this.ways = ways;
        }
    }

    static final class Issue {
        final Relation route;
        final boolean gap;
        final List<Way> ways;
        final List<Way> replacementWays;
        private final String from;
        private final String to;
        /** All ways of the active route between the two stops, not only where the routes differ. */
        private List<Way> span = List.of();
        /** All ways of the other route between the two stops. */
        private List<Way> otherSpan = List.of();

        Issue(Relation route, Way way, boolean gap) {
            this.route = route;
            this.gap = gap;
            ways = List.of(way);
            replacementWays = List.of();
            from = null;
            to = null;
        }

        Issue(Relation route, List<Way> ways, String from, String to) {
            this(route, ways, List.of(), from, to);
        }

        Issue(Relation route, List<Way> ways, List<Way> replacementWays, String from, String to) {
            this(route, ways, replacementWays, from, to, false);
        }

        Issue(Relation route, List<Way> ways, List<Way> replacementWays, String from, String to, boolean gap) {
            this.route = route;
            this.ways = List.copyOf(ways);
            this.replacementWays = List.copyOf(replacementWays);
            this.from = from;
            this.to = to;
            this.gap = gap;
        }

        /** Returns a gap between two ways, not between two stops, that was closed in the active route. */
        static Issue sameGap(Relation route, List<Way> ways, List<Way> replacementWays) {
            return new Issue(route, ways, replacementWays, null, null, true);
        }

        /** Returns the same difference seen from the active route: its ways, to be replaced by those of the other route. */
        Issue reversed(Relation active) {
            return new Issue(active, replacementWays, ways, from, to);
        }

        Optional<Command> createReplacementCommand() {
            if (replacementWays.isEmpty() || ways.isEmpty() || ways.equals(replacementWays)) {
                return Optional.empty();
            }
            List<RelationMember> members = new ArrayList<>(route.getMembers());
            int matchStart = findUniqueWaySlice(members, ways);
            if (matchStart < 0) {
                return Optional.empty();
            }
            String role = uniformRole(members.subList(matchStart, matchStart + ways.size()));
            members.subList(matchStart, matchStart + ways.size()).clear();
            List<RelationMember> replacements = replacementWays.stream()
                    .map(way -> new RelationMember(role, way))
                    .collect(Collectors.toList());
            members.addAll(matchStart, replacements);
            Relation updated = new Relation(route);
            updated.setMembers(members);
            return Optional.of(new ChangeCommand(route, updated));
        }

        private static int findUniqueWaySlice(List<RelationMember> members, List<Way> target) {
            int match = -1;
            int limit = members.size() - target.size();
            for (int start = 0; start <= limit; start++) {
                if (!matchesWaySlice(members, start, target)) {
                    continue;
                }
                if (match >= 0) {
                    return -1;
                }
                match = start;
            }
            return match;
        }

        private static boolean matchesWaySlice(List<RelationMember> members, int start, List<Way> target) {
            for (int i = 0; i < target.size(); i++) {
                RelationMember member = members.get(start + i);
                if (!member.isWay() || PTStop.isPTStop(member) || !member.getWay().equals(target.get(i))) {
                    return false;
                }
            }
            return true;
        }

        private static String uniformRole(List<RelationMember> slice) {
            String role = slice.get(0).getRole();
            for (int i = 1; i < slice.size(); i++) {
                if (!role.equals(slice.get(i).getRole())) {
                    return "";
                }
            }
            return role;
        }

        @Override
        public String toString() {
            String name = route.getDisplayName(DefaultNameFormatter.getInstance());
            if (from != null && gap) {
                return tr("{0} has a gap between {1} and {2}", name, from, to);
            }
            if (from != null) {
                return tr("{0} uses different ways between {1} and {2}", name, from, to);
            }
            if (gap && !replacementWays.isEmpty()) {
                return tr("{0} has the same gap", name);
            }
            return gap ? tr("{0} (gap at a shared one-way)", name) : tr("{0} (travels against a shared one-way)", name);
        }
    }
}
