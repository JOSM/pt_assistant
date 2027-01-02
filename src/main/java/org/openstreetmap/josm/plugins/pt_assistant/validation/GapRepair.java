// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;

import org.openstreetmap.josm.command.ChangeMembersCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionType;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionTypeCalculator;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;

/**
 * Finds the smallest change of the ways around a gap that closes it, and that does not send the vehicles against a oneway
 * street. Where a street has a side for each direction, a route often has both of them, and only one is right.
 */
final class GapRepair {

    /** How many ways next to each other can be changed. */
    private static final int MOST_WAYS = 3;
    private static final int MOST_REMOVED = 2;
    private static final int MOST_ADDED = 1;

    private GapRepair() {
    }

    /**
     * A change of the ways between two others.
     *
     * @param before the way before them, which stays
     * @param old the ways that the route has there now
     * @param ways the ways that it gets
     * @param after the way after them, which stays
     */
    record Change(Way before, List<Way> old, List<Way> ways, Way after) {

        /** Returns this change without the ways at its ends that stay where they are. */
        Change trimmed() {
            if (old.isEmpty() || ways.isEmpty()) {
                return this;
            }
            int end = old.size() - 1;
            int newEnd = ways.size() - 1;
            return old.get(0).equals(ways.get(0))
                ? new Change(old.get(0), old.subList(1, end + 1), ways.subList(1, newEnd + 1), after).trimmed()
                : old.get(end).equals(ways.get(newEnd))
                ? new Change(before, old.subList(0, end), ways.subList(0, newEnd), old.get(end)).trimmed() : this;
        }

        /** Returns the ways that leave the route. */
        List<Way> removed() {
            return without(old, ways);
        }

        /** Returns the ways that are new in the route. */
        List<Way> added() {
            return without(ways, old);
        }

        /** Returns whether ways are only taken out, and the others stay as they are. */
        boolean isOnlyRemoval() {
            return !removed().isEmpty() && without(old, removed()).equals(ways);
        }

        private int size() {
            return removed().size() + added().size();
        }

        private static List<Way> without(List<Way> all, List<Way> some) {
            List<Way> rest = new ArrayList<>(all);
            some.forEach(rest::remove);
            return rest;
        }
    }

    /**
     * Finds the change that closes a gap.
     *
     * @param route the route
     * @param itinerary the members for its ways, in order
     * @param gapAfter the index of the way right before the gap
     * @param withStop the ways at the stops of the route, which have to stay
     * @return the smallest change, if there is one
     */
    static Optional<Change> find(Relation route, List<RelationMember> itinerary, int gapAfter, Collection<Way> withStop) {
        List<Way> ways = itinerary.stream().map(RelationMember::getWay).toList();
        Map<Change, Long> found = new LinkedHashMap<>();
        for (int length = 0; length <= MOST_WAYS; length++) {
            for (int from = Math.max(1, gapAfter + 1 - length); from <= gapAfter + 1 && from + length < ways.size(); from++) {
                Way before = ways.get(from - 1);
                Way after = ways.get(from + length);
                List<Way> old = ways.subList(from, from + length);
                for (List<Way> path : paths(route, before, old, after)) {
                    Change change = new Change(before, List.copyOf(old), path, after);
                    if (change.removed().size() <= MOST_REMOVED && Collections.disjoint(change.removed(), withStop)) {
                        gapsAfter(route, itinerary, from, change).ifPresent(gaps -> found.put(change, gaps));
                    }
                }
            }
        }
        // one change can close the next gap too; of two that are as good, the one that looks at fewer ways was found first
        return found.keySet().stream().min(Comparator.<Change, Long>comparing(found::get).thenComparing(Change::size))
            .map(Change::trimmed);
    }

    /** Returns the ways to get from one way to another with the ways that are there now, and at most one new one. */
    private static List<List<Way>> paths(Relation route, Way before, List<Way> old, Way after) {
        List<List<Way>> found = new ArrayList<>();
        for (Node start : WayUtils.entrances(before)) {
            extend(route, start, List.of(before), old, after, found);
        }
        return found;
    }

    /**
     * Goes on from a node, to all ways that can be used from there.
     *
     * @param path the way before the change, and the ways so far
     */
    private static void extend(Relation route, Node at, List<Way> path, List<Way> old, Way after, List<List<Way>> found) {
        if (WayUtils.entrances(after).contains(at)) {
            List<Way> ways = path.subList(1, path.size());
            if (!found.contains(ways)) {
                found.add(ways);
            }
            return;
        }
        for (Way way : at.getParentWays()) {
            long added = path.stream().skip(1).filter(w -> !old.contains(w)).count();
            if (path.size() > MOST_WAYS || path.contains(way) || !way.isUsable()
                    || !(old.contains(way) || (added < MOST_ADDED && canUse(route, way)))) {
                continue;
            }
            Set<Node> entrances = WayUtils.entrances(way);
            int oneway = RouteUtils.isOnewayForPublicTransport(way, route);
            if (!entrances.contains(at)
                    || (!way.isClosed() && oneway != 0 && at.equals(oneway == 1 ? way.lastNode() : way.firstNode()))) {
                continue;
            }
            List<Way> longer = new ArrayList<>(path);
            longer.add(way);
            entrances.stream().filter(n -> !n.equals(at)).forEach(n -> extend(route, n, longer, old, after, found));
        }
    }

    /** Returns whether the vehicles of the route can use a way: a tram track is no way for a bus route. */
    private static boolean canUse(Relation route, Way way) {
        boolean known = route.hasTag("route", "bus", "coach", "share_taxi", "tram", "subway", "light_rail", "rail",
            "train", "monorail", "trolleybus");
        return known ? StopWayFinder.isWaySuitableForMode(route, way) : RouteUtils.isWaySuitableForPublicTransport(way);
    }

    /**
     * Returns how many gaps a change leaves: nothing if there are not fewer, if there is still one where it was made, or
     * if a way near it is driven against its direction.
     */
    private static Optional<Long> gapsAfter(Relation route, List<RelationMember> itinerary, int from, Change change) {
        List<RelationMember> changed = new ArrayList<>(itinerary);
        List<RelationMember> place = changed.subList(from, from + change.old().size());
        place.clear();
        place.addAll(members(change));
        List<WayConnectionType> links = links(changed);
        int to = from + change.ways().size();
        boolean isGood = IntStream.range(from - 1, to).allMatch(i -> links.get(i).linkNext)
            && IntStream.range(Math.max(0, from - MOST_WAYS), Math.min(changed.size(), to + MOST_WAYS))
                .noneMatch(RouteUtils.waysAgainstOneway(route, changed)::contains)
            && countGaps(links) < countGaps(links(itinerary));
        return isGood ? Optional.of(countGaps(links)) : Optional.empty();
    }

    private static List<RelationMember> members(Change change) {
        return change.ways().stream().map(way -> new RelationMember("", way)).toList();
    }

    private static List<WayConnectionType> links(List<RelationMember> itinerary) {
        return new WayConnectionTypeCalculator().updateLinks(itinerary);
    }

    private static long countGaps(List<WayConnectionType> links) {
        return links.stream().limit(Math.max(0, links.size() - 1)).filter(link -> !link.linkNext).count();
    }

    /** Returns the members for the ways that a route drives along, without its stops. */
    static List<RelationMember> itinerary(List<RelationMember> members) {
        return members.stream().filter(m -> m.isWay() && RouteUtils.isPTWay(m)).toList();
    }

    /**
     * Returns the command that makes a change.
     *
     * @param route the route
     * @param change the change
     * @return the command; null if the route or its ways were edited since, and the change does not fit any more
     */
    static Command command(Relation route, Change change) {
        List<RelationMember> itinerary = itinerary(route.getMembers());
        List<Way> stretch = new ArrayList<>(List.of(change.before()));
        stretch.addAll(change.old());
        stretch.add(change.after());
        int from = Collections.indexOfSubList(itinerary.stream().map(RelationMember::getWay).toList(), stretch) + 1;
        if (from == 0 || gapsAfter(route, itinerary, from, change).isEmpty()) {
            return null;
        }
        List<RelationMember> members = new ArrayList<>(route.getMembers());
        // the members themselves, as the route can have a way more than once
        List<Integer> places = IntStream.range(0, members.size())
            .filter(i -> members.get(i).isWay() && RouteUtils.isPTWay(members.get(i))).boxed().toList();
        for (int i = from + change.old().size() - 1; i >= from; i--) {
            members.remove((int) places.get(i));
        }
        members.addAll(places.get(from - 1) + 1, members(change));
        return new ChangeMembersCommand(route, members);
    }
}
