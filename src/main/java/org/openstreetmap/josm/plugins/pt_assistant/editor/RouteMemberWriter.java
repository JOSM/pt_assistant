// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;

/**
 * Edits of a route relation's members that keep them in PTv2 order: all stops first (each stop's stop_position and
 * platform together), then the ways, then anything else. Works on member lists only, so it is easy to test.
 */
public final class RouteMemberWriter {

    /**
     * The stops of a route as groups of consecutive stop members belonging to the same stop.
     *
     * @param members the route's members
     * @param groups each group's member indices, in member order
     */
    public record Stops(List<RelationMember> members, List<List<Integer>> groups) {

        /** Returns the index of the group holding member {@code memberIndex}, or -1. */
        public int groupOf(int memberIndex) {
            for (int g = 0; g < groups.size(); g++) {
                if (groups.get(g).contains(memberIndex)) {
                    return g;
                }
            }
            return -1;
        }
    }

    private RouteMemberWriter() {
    }

    /**
     * Groups the route's members into stops, using the given function to tell which stop a member belongs to.
     *
     * @param stopOf the stop a platform or stop_position belongs to (e.g. from the network); members mapping to the
     * same non-null value next to each other form one group
     */
    public static Stops stops(List<RelationMember> members, Function<OsmPrimitive, Object> stopOf) {
        List<List<Integer>> groups = new ArrayList<>();
        Object previous = null;
        for (int i = 0; i < members.size(); i++) {
            RelationMember m = members.get(i);
            if (!PTStop.isPTStop(m)) {
                previous = null;
                continue;
            }
            Object stop = stopOf.apply(m.getMember());
            Object key = stop != null ? stop : m.getMember();
            if (previous != null && previous.equals(key) && !groups.isEmpty()) {
                groups.get(groups.size() - 1).add(i);
            } else {
                List<Integer> group = new ArrayList<>();
                group.add(i);
                groups.add(group);
            }
            previous = key;
        }
        return new Stops(members, groups);
    }

    /** Returns the members in PTv2 order with the stop groups in the given order. */
    public static List<RelationMember> write(Stops stops, List<Integer> groupOrder) {
        List<RelationMember> out = new ArrayList<>();
        java.util.Set<Integer> stopMembers = new java.util.HashSet<>();
        for (int g : groupOrder) {
            for (int i : stops.groups().get(g)) {
                out.add(stops.members().get(i));
                stopMembers.add(i);
            }
        }
        stops.groups().forEach(stopMembers::addAll);
        List<RelationMember> others = new ArrayList<>();
        for (int i = 0; i < stops.members().size(); i++) {
            RelationMember m = stops.members().get(i);
            if (stopMembers.contains(i)) {
                continue;
            }
            if (m.isWay()) {
                out.add(m);
            } else {
                others.add(m);
            }
        }
        out.addAll(others);
        return out;
    }

    private static List<Integer> identity(int n) {
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            order.add(i);
        }
        return order;
    }

    /** Returns the members without the given ones. */
    public static List<RelationMember> remove(List<RelationMember> members, Collection<Integer> indices) {
        List<RelationMember> out = new ArrayList<>();
        for (int i = 0; i < members.size(); i++) {
            if (!indices.contains(i)) {
                out.add(members.get(i));
            }
        }
        return out;
    }

    /** Returns the members with stop group {@code group} swapped with its neighbour ({@code delta} -1 or +1). */
    public static List<RelationMember> moveStop(Stops stops, int group, int delta) {
        List<Integer> order = identity(stops.groups().size());
        int other = group + delta;
        if (group < 0 || other < 0 || other >= order.size()) {
            return stops.members();
        }
        Collections.swap(order, group, other);
        return write(stops, order);
    }

    /**
     * Orders the stops by their position along the path. A stop without a position stays right after the stop
     * before it.
     *
     * @param positions each group's position along the path, NaN if unknown
     */
    public static List<RelationMember> sortAlongPath(Stops stops, List<Double> positions) {
        List<Double> keys = effectiveKeys(positions);
        List<Integer> order = identity(stops.groups().size());
        order.sort((a, b) -> Double.compare(keys.get(a), keys.get(b)));
        return write(stops, order);
    }

    private static List<Double> effectiveKeys(List<Double> positions) {
        List<Double> keys = new ArrayList<>();
        double last = Double.NEGATIVE_INFINITY;
        for (Double p : positions) {
            if (p != null && !p.isNaN()) {
                last = p;
            }
            keys.add(last);
        }
        return keys;
    }

    /**
     * Inserts new stops, each a group of members, at their positions along the path among the existing stops,
     * which keep their order.
     *
     * @param positions positions of the existing groups (NaN if unknown)
     * @param newGroups the new stops' members (stop_position before platform)
     * @param newPositions their positions along the path
     */
    public static List<RelationMember> insertStops(Stops stops, List<Double> positions,
            List<List<RelationMember>> newGroups, List<Double> newPositions) {
        List<Double> keys = effectiveKeys(positions);
        List<List<RelationMember>> groups = new ArrayList<>();
        for (List<Integer> g : stops.groups()) {
            groups.add(g.stream().map(stops.members()::get).toList());
        }
        List<Double> groupKeys = new ArrayList<>(keys);
        for (int n = 0; n < newGroups.size(); n++) {
            double at = newPositions.get(n);
            int insert = groups.size();
            for (int g = 0; g < groupKeys.size(); g++) {
                if (groupKeys.get(g) > at) {
                    insert = g;
                    break;
                }
            }
            groups.add(insert, newGroups.get(n));
            groupKeys.add(insert, at);
        }
        List<RelationMember> out = new ArrayList<>();
        groups.forEach(out::addAll);
        java.util.Set<Integer> stopMembers = new java.util.HashSet<>();
        stops.groups().forEach(stopMembers::addAll);
        List<RelationMember> others = new ArrayList<>();
        for (int i = 0; i < stops.members().size(); i++) {
            RelationMember m = stops.members().get(i);
            if (!stopMembers.contains(i)) {
                if (m.isWay()) {
                    out.add(m);
                } else {
                    others.add(m);
                }
            }
        }
        out.addAll(others);
        return out;
    }

    /**
     * Inserts ways into the route members after the given member.
     *
     * @param afterMember index of the way member after which to insert, or -1 to append after the last way
     * @return the members with the ways inserted (role "")
     */
    public static List<RelationMember> insertWays(List<RelationMember> members, int afterMember, List<Way> ways) {
        List<RelationMember> out = new ArrayList<>(members);
        int at = afterMember + 1;
        if (afterMember < 0) {
            at = 0;
            for (int i = 0; i < members.size(); i++) {
                if (members.get(i).isWay() || PTStop.isPTStop(members.get(i))) {
                    at = i + 1;
                }
            }
        }
        List<RelationMember> added = ways.stream().filter(Objects::nonNull).map(w -> new RelationMember("", w)).toList();
        out.addAll(Math.min(at, out.size()), added);
        return out;
    }

    /** Returns the members for the opposite direction: stops and ways in reverse order, each stop's members kept together. */
    public static List<RelationMember> reverse(Stops stops) {
        List<Integer> order = identity(stops.groups().size());
        Collections.reverse(order);
        List<RelationMember> written = write(stops, order);
        int firstWay = stops.groups().stream().mapToInt(List::size).sum();
        List<RelationMember> out = new ArrayList<>(written.subList(0, firstWay));
        List<RelationMember> ways = new ArrayList<>();
        List<RelationMember> others = new ArrayList<>();
        for (RelationMember m : written.subList(firstWay, written.size())) {
            (m.isWay() ? ways : others).add(m);
        }
        Collections.reverse(ways);
        out.addAll(ways);
        out.addAll(others);
        return out;
    }
}
