// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/**
 * The roles that say that one can only get on at the first stop of a route and only get off at the last one:
 * {@code platform_entry_only} and {@code stop_entry_only}, {@code platform_exit_only} and {@code stop_exit_only}.
 * Not every mapper wants them, so they are only given if the GTFS profile of the operator says so, and only
 * to a route that is changed for another reason.
 */
public final class EndStopRoles {

    private static final String ENTRY_ONLY = "_entry_only";
    private static final String EXIT_ONLY = "_exit_only";

    private EndStopRoles() {
    }

    /**
     * Returns the members a route is to get, with the roles of its first and last stop.
     *
     * @param route the route, as it is before the change
     * @param after the members the change gives it
     * @param wanted tells for which routes the user wants these roles
     * @return {@code after} itself if they are not wanted, the relation is no PTv2 route, or the change leaves the
     * members as they are; else the members with those roles. A stop that was the first or the last one and is not any
     * more gets its plain role back. The other stops keep their roles: a feed or a mapper can say the same of them
     */
    public static List<RelationMember> afterChange(Relation route, List<RelationMember> after,
            Predicate<Relation> wanted) {
        if (!RouteUtils.isVersionTwoPTRoute(route) || after.equals(route.getMembers()) || !wanted.test(route)) {
            return after;
        }
        return assign(route.getMembers(), after);
    }

    /** Returns the members with the roles of the first and last stop, whether they are wanted or not. */
    public static List<RelationMember> assign(List<RelationMember> before, List<RelationMember> after) {
        List<RelationMember> out = new ArrayList<>(after);
        Set<OsmPrimitive> oldFirst = primitives(before, end(before, true));
        Set<OsmPrimitive> oldLast = primitives(before, end(before, false));
        for (int i = 0; i < out.size(); i++) {
            RelationMember m = out.get(i);
            if ((m.getRole().endsWith(ENTRY_ONLY) && oldFirst.contains(m.getMember()))
                    || (m.getRole().endsWith(EXIT_ONLY) && oldLast.contains(m.getMember()))) {
                setRole(out, i, "");
            }
        }
        return assign(out);
    }

    /** Returns the members with the roles of the first and last stop; the roles of the others stay as they are. */
    public static List<RelationMember> assign(List<RelationMember> members) {
        List<RelationMember> out = new ArrayList<>(members);
        List<Integer> first = end(members, true);
        List<Integer> last = end(members, false);
        if (first.stream().anyMatch(last::contains)) {
            return out; // one stop is no route yet
        }
        first.forEach(i -> setRole(out, i, ENTRY_ONLY));
        last.forEach(i -> setRole(out, i, EXIT_ONLY));
        return out;
    }

    private static void setRole(List<RelationMember> members, int index, String suffix) {
        RelationMember m = members.get(index);
        StopRoles.Kind kind = StopRoles.kindOf(m);
        if (kind != null) {
            members.set(index, new RelationMember((kind == StopRoles.Kind.STOP_POSITION ? "stop" : "platform") + suffix,
                m.getMember()));
        }
    }

    private static Set<OsmPrimitive> primitives(List<RelationMember> members, List<Integer> indices) {
        Set<OsmPrimitive> found = new HashSet<>();
        indices.forEach(i -> found.add(members.get(i).getMember()));
        return found;
    }

    /**
     * Returns the indices of the first or last stop: one member, or a platform and its stop_position. Those are next
     * to each other, or, in a route that lists all its stop_positions apart from its platforms, each at the end of
     * its own list.
     */
    private static List<Integer> end(List<RelationMember> members, boolean atStart) {
        int found = -1;
        int previous = -1;
        for (int step = 0; step < members.size(); step++) {
            int i = atStart ? step : members.size() - 1 - step;
            RelationMember m = members.get(i);
            StopRoles.Kind kind = StopRoles.kindOf(m);
            if (kind == null) {
                continue;
            }
            if (found < 0) {
                found = i;
            } else if (kind != StopRoles.kindOf(members.get(found))) {
                // nothing is known of members that are not downloaded: only next to each other they are one stop
                boolean known = !m.getMember().isIncomplete() && !members.get(found).getMember().isIncomplete();
                return (previous == found || known) && StopRoles.sameStop(members.get(found), m)
                    ? List.of(found, i) : List.of(found);
            }
            previous = i;
        }
        return found < 0 ? List.of() : List.of(found);
    }
}
