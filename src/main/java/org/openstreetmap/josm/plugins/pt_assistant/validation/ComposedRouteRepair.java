// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.Route;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.StopCall;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.WayOccurrence;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteSegment;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTWay;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;

/** Finds continuous directed donor paths and validates them against each recipient. */
final class ComposedRouteRepair {
    private final Map<Relation, List<WayOccurrence>> paths = new LinkedHashMap<>();
    private final Map<Relation, List<StopCall>> stops = new LinkedHashMap<>();
    private final Map<Way, List<RouteOccurrence>> byWay = new HashMap<>();

    ComposedRouteRepair(ComposedBusRoutes routes) {
        for (Route route : routes.routes()) {
            stops.put(route.relation(), route.stops());
            List<WayOccurrence> occurrences = route.path().stream()
                    .flatMap(entry -> entry.ways().stream()).collect(Collectors.toList());
            paths.put(route.relation(), occurrences);
            for (int i = 0; i + 1 < occurrences.size(); i++) {
                byWay.computeIfAbsent(occurrences.get(i).way(), ignored -> new ArrayList<>())
                        .add(new RouteOccurrence(route.relation(), occurrences, i));
            }
        }
    }

    List<Donor> findDonors(PTRouteSegment segment) {
        Target target = target(segment);
        if (target == null) {
            return new ArrayList<>();
        }
        Map<List<Way>, Donor> choices = new LinkedHashMap<>();
        for (RouteOccurrence occurrence : byWay.getOrDefault(target.first.way(), Collections.emptyList())) {
            if (occurrence.relation == target.relation) {
                continue;
            }
            List<WayOccurrence> route = occurrence.route;
            int start = occurrence.start;
            for (int end = start + 1; end < route.size(); end++) {
                if (!joins(route.get(end - 1), route.get(end))
                        || route.get(end - 1).memberIndex() + 1 != route.get(end).memberIndex()) {
                    break;
                }
                if (route.get(end).way() == target.last.way()) {
                    List<WayOccurrence> path = route.subList(start, end + 1);
                    if (target.accepts(path)) {
                        List<Way> ways = path.stream().map(WayOccurrence::way).collect(Collectors.toList());
                        choices.computeIfAbsent(ways, key -> new Donor(path)).relations.add(occurrence.relation);
                    }
                }
            }
        }
        return new ArrayList<>(choices.values());
    }

    private static final class RouteOccurrence {
        private final Relation relation;
        private final List<WayOccurrence> route;
        private final int start;

        private RouteOccurrence(Relation relation, List<WayOccurrence> route, int start) {
            this.relation = relation;
            this.route = route;
            this.start = start;
        }
    }

    Target target(PTRouteSegment segment) {
        Relation relation = segment.getRelation();
        List<WayOccurrence> path = paths.get(relation);
        List<RelationMember> expected = segment.getPTWays().stream().map(RelationMember::new)
                .collect(Collectors.toList());
        if (path == null || expected.size() < 2 || expected.stream().anyMatch(member -> !member.isWay())) {
            return null;
        }
        List<RelationMember> members = relation.getMembers();
        int start = Collections.indexOfSubList(members, expected);
        if (start < 0 || start != Collections.lastIndexOfSubList(members, expected)) {
            return null;
        }
        int end = start + expected.size() - 1;
        for (int index = 0; index + 1 < path.size(); index++) {
            if (path.get(index).memberIndex() == start) {
                int last = index + expected.size() - 1;
                if (last >= path.size() || path.get(last).memberIndex() != end) {
                    return null;
                }
                WayOccurrence before = index == 0 ? null : path.get(index - 1);
                WayOccurrence after = last + 1 == path.size() ? null : path.get(last + 1);
                return new Target(segment, members, path.get(index), path.get(last), before, after,
                        stops.get(relation));
            }
        }
        return null;
    }

    static Optional<Command> createCommand(List<Target> targets, Donor donor) {
        Map<Relation, List<Target>> byRoute = new LinkedHashMap<>();
        for (Target target : targets) {
            if (!target.snapshot.equals(target.relation.getMembers()) || !target.accepts(donor.path)) {
                return Optional.empty();
            }
            byRoute.computeIfAbsent(target.relation, key -> new ArrayList<>()).add(target);
        }

        List<Command> changes = new ArrayList<>();
        for (Map.Entry<Relation, List<Target>> entry : byRoute.entrySet()) {
            Relation route = entry.getKey();
            List<RelationMember> members = new ArrayList<>(route.getMembers());
            entry.getValue().sort(Comparator.comparingInt((Target target) -> target.first.memberIndex()).reversed());
            int changedFrom = members.size();
            for (Target target : entry.getValue()) {
                int from = target.first.memberIndex();
                int end = target.last.memberIndex();
                if (end > changedFrom) {
                    return Optional.empty();
                }
                List<RelationMember> replacement = donor.path.subList(1, donor.path.size() - 1).stream()
                        .map(way -> new RelationMember("", way.way())).collect(Collectors.toList());
                members.subList(from + 1, end).clear();
                members.addAll(from + 1, replacement);
                changedFrom = from;
            }
            Relation modified = new Relation(route);
            modified.setMembers(members);
            changes.add(new ChangeCommand(route, modified));
        }
        return changes.isEmpty() ? Optional.empty()
                : Optional.of(new SequenceCommand(tr("Repair shared bus route section"), changes));
    }

    private static boolean joins(WayOccurrence left, WayOccurrence right) {
        List<Node> from = left.nodes();
        List<Node> to = right.nodes();
        return !from.isEmpty() && !to.isEmpty() && from.get(from.size() - 1) == to.get(0);
    }

    static final class Donor {
        final List<WayOccurrence> path;
        final Set<Relation> relations = new LinkedHashSet<>();

        Donor(List<WayOccurrence> path) {
            this.path = List.copyOf(path);
        }

        boolean samePath(Donor previous) {
            if (path.size() != previous.path.size()) {
                return false;
            }
            for (int i = 0; i < path.size(); i++) {
                WayOccurrence current = path.get(i);
                WayOccurrence other = previous.path.get(i);
                if (current.way() != other.way() || !current.nodes().equals(other.nodes())) {
                    return false;
                }
            }
            return true;
        }
    }

    static final class Target {
        final Relation relation;
        final List<RelationMember> snapshot;
        final WayOccurrence first;
        final WayOccurrence last;
        private final WayOccurrence before;
        private final WayOccurrence after;
        private final Node firstStop;
        private final Node lastStop;
        private final List<Node> intermediateStops;
        private final boolean identifiedStopRange;

        Target(PTRouteSegment segment, List<RelationMember> members, WayOccurrence first, WayOccurrence last,
                WayOccurrence before, WayOccurrence after, List<StopCall> calls) {
            relation = segment.getRelation();
            snapshot = List.copyOf(members);
            this.first = first;
            this.last = last;
            this.before = before;
            this.after = after;
            firstStop = resolveStop(segment.getFirstStop(), calls, first.memberIndex());
            lastStop = resolveStop(segment.getLastStop(), calls, last.memberIndex());
            int fromCall = callIndex(calls, segment.getFirstStop(), first.memberIndex());
            int toCall = callIndex(calls, segment.getLastStop(), last.memberIndex());
            identifiedStopRange = fromCall >= 0 && toCall > fromCall;
            intermediateStops = new ArrayList<>();
            if (identifiedStopRange) {
                for (StopCall call : calls.subList(fromCall + 1, toCall)) {
                    RelationMember member = call.member();
                    Node node = member.isNode() && StopUtils.isStopPosition(member.getNode())
                            ? member.getNode() : call.node();
                    if (node != null && (intermediateStops.isEmpty()
                            || intermediateStops.get(intermediateStops.size() - 1) != node)) {
                        intermediateStops.add(node);
                    }
                }
            }
        }

        private static int callIndex(List<StopCall> calls, PTStop stop, int wayMemberIndex) {
            if (stop == null) {
                return -1;
            }
            RelationMember member = stop.getStopPositionRM() == null ? stop.getPlatformRM() : stop.getStopPositionRM();
            if (member == null) {
                return -1;
            }
            int matchingCall = -1;
            int matchingCalls = 0;
            int matchingOccurrence = -1;
            for (int i = 0; i < calls.size(); i++) {
                StopCall call = calls.get(i);
                if (call.member().getMember() == member.getMember()) {
                    matchingCall = i;
                    matchingCalls++;
                    if (call.wayMemberIndex() == wayMemberIndex) {
                        if (matchingOccurrence >= 0) {
                            return -1;
                        }
                        matchingOccurrence = i;
                    }
                }
            }
            return matchingCalls == 1 ? matchingCall : matchingOccurrence;
        }

        private static Node resolveStop(PTStop stop, List<StopCall> calls, int wayMemberIndex) {
            if (stop == null || stop.getStopPosition() != null) {
                return stop == null ? null : stop.getStopPosition();
            }
            return calls.stream().filter(call -> call.wayMemberIndex() == wayMemberIndex
                    && call.member().equals(stop.getPlatformRM())).map(StopCall::node).findFirst().orElse(null);
        }

        boolean accepts(List<WayOccurrence> replacement) {
            WayOccurrence start = replacement.get(0);
            WayOccurrence end = replacement.get(replacement.size() - 1);
            if (!identifiedStopRange || first.way() != start.way() || last.way() != end.way()
                    || !matchesDirection(first, start) || !matchesDirection(last, end)
                    || (before != null && !joins(before, start))
                    || (after != null && !joins(end, after))
                    || (first.nodes().isEmpty() && before == null && firstStop == null)
                    || (last.nodes().isEmpty() && after == null && lastStop == null)) {
                return false;
            }
            if ((firstStop != null && !start.nodes().contains(firstStop))
                    || (lastStop != null && !end.nodes().contains(lastStop))) {
                return false;
            }
            int nextStop = 0;
            for (int i = 0; i < replacement.size(); i++) {
                WayOccurrence occurrence = replacement.get(i);
                if (occurrence.nodes().size() < 2 || !allowsBusTravel(occurrence)
                        || (i > 0 && !joins(replacement.get(i - 1), occurrence))) {
                    return false;
                }
                List<Node> nodes = occurrence.nodes();
                int startIndex = i == 0 && firstStop != null ? nodes.indexOf(firstStop) : 0;
                int endIndex = i == replacement.size() - 1 && lastStop != null
                        ? nodes.lastIndexOf(lastStop) + 1 : nodes.size();
                for (int j = startIndex; j < endIndex; j++) {
                    while (nextStop < intermediateStops.size() && intermediateStops.get(nextStop) == nodes.get(j)) {
                        nextStop++;
                    }
                }
            }
            if (nextStop < intermediateStops.size()) {
                return false;
            }
            List<RelationMember> ways = replacementWays(replacement).stream().map(RelationMember::new)
                    .collect(Collectors.toList());
            return !snapshot.subList(first.memberIndex(), last.memberIndex() + 1).equals(ways);
        }

        List<PTWay> replacementWays(List<WayOccurrence> path) {
            List<PTWay> ways = new ArrayList<>();
            ways.add(new PTWay(snapshot.get(first.memberIndex())));
            for (WayOccurrence way : path.subList(1, path.size() - 1)) {
                ways.add(new PTWay(new RelationMember("", way.way())));
            }
            ways.add(new PTWay(snapshot.get(last.memberIndex())));
            return ways;
        }

        private static boolean matchesDirection(WayOccurrence original, WayOccurrence replacement) {
            return original.nodes().isEmpty() || original.nodes().equals(replacement.nodes());
        }

        private static boolean allowsBusTravel(WayOccurrence occurrence) {
            Way way = occurrence.way();
            if (!RouteUtils.isWaySuitableForBuses(way) || WayUtils.isUnderConstruction(way)) {
                return false;
            }
            int oneway = RouteUtils.isOnewayForPublicTransport(way);
            if (oneway == 0) {
                return true;
            }
            List<Node> road = way.getNodes();
            List<Node> traversal = occurrence.nodes();
            for (int i = 1; i < traversal.size(); i++) {
                Node from = traversal.get(i - 1);
                Node to = traversal.get(i);
                boolean allowed = false;
                for (int j = 1; j < road.size(); j++) {
                    if (road.get(oneway > 0 ? j - 1 : j) == from && road.get(oneway > 0 ? j : j - 1) == to) {
                        allowed = true;
                        break;
                    }
                }
                if (!allowed) {
                    return false;
                }
            }
            return true;
        }
    }
}
