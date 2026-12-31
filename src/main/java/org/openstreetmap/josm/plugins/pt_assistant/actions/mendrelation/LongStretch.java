// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxGuide;
import org.openstreetmap.josm.plugins.pt_assistant.gui.PTAssistantPaintVisitor;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.CachedHops;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.LearnedHops;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.LearnedHops.Hop;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;

/**
 * The ways another route takes over the stops that follow in this one, from the white way past the next way of the
 * route: with them, several gaps are closed at once.
 *
 * @param ways the ways after the white way, up to the way of the route that the stretch ends at, which is not among them
 * @param toNext how many of the ways lead to the next way of the route; 0 if the stretch does not go over that one
 * @param target the index of the member that the stretch ends at
 * @param lines the public numbers of the lines that take these ways
 * @param missing the ids of the ways that are not loaded; {@code ways} is empty if there are any
 */
record LongStretch(List<Way> ways, int toNext, int target, Set<String> lines, List<Long> missing) {

    /** A place on the path of the other route where it goes over a way of this one. */
    private record Meeting(int member, int at) {
    }

    /**
     * Finds the stretch that goes furthest along the route.
     *
     * @param members the members of the route as they are being edited
     * @param index the index of the white way
     * @param exit the node where the route leaves the white way; null if that is not known
     * @param routes the other routes, those to prefer first
     * @param guide the GPX track to stay on, or null
     * @param unloaded whether a stretch may have ways that are not loaded
     * @return the stretch; null if no other route closes a gap past the next way of the route
     */
    static LongStretch find(Relation route, List<RelationMember> members, int index, Node exit,
            Collection<CachedHops.Route> routes, GpxGuide guide, boolean unloaded) {
        DataSet data = route.getDataSet();
        List<String> stops = stopKeys(members);
        List<Integer> ahead = new ArrayList<>();
        for (int i = index + 1; i < members.size(); i++) {
            if (PublicTransportMendRelationAction.isRouteWayMember(members.get(i))) {
                ahead.add(i);
            }
        }
        if (data == null || ahead.size() < 2 || stops.size() < 3) {
            return null;
        }
        Way white = members.get(index).getWay();
        LongStretch best = null;
        List<Long> bestIds = List.of();
        for (CachedHops.Route other : routes) {
            for (List<Long> run : runs(other.hops(), stops)) {
                for (int at = run.indexOf(white.getUniqueId()); at >= 0 && at < run.size() - 1; at = next(run, at)) {
                    List<Long> ids = run.subList(at + 1, run.size());
                    LongStretch found = along(route, data, members, white, exit, ahead, ids, guide, unloaded);
                    if (found == null) {
                        continue;
                    }
                    List<Long> path = ids.subList(0, lengthTo(ids, members, ahead, found.target()));
                    if (best != null && found.target() == best.target() && path.equals(bestIds)) {
                        addLine(best, other);
                    } else if (best == null || found.target() > best.target()) {
                        best = found;
                        bestIds = List.copyOf(path);
                        addLine(best, other);
                    }
                }
            }
        }
        return best;
    }

    private static void addLine(LongStretch stretch, CachedHops.Route other) {
        if (other.ref() != null && !other.ref().isBlank()) {
            stretch.lines().add(other.ref());
        }
    }

    private static int next(List<Long> run, int at) {
        int k = run.subList(at + 1, run.size()).indexOf(run.get(at));
        return k < 0 ? -1 : at + 1 + k;
    }

    /** Returns the keys of the stops of the route, in order. */
    static List<String> stopKeys(List<RelationMember> members) {
        return members.stream().filter(m -> StopLegConnector.isStopMember(m) && m.getMember() != null)
            .map(m -> LearnedHops.key(m.getMember())).toList();
    }

    /** Returns the ways of the other route over each series of stops that this route has in the same order. */
    static List<List<Long>> runs(List<Hop> hops, List<String> stops) {
        List<List<Long>> out = new ArrayList<>();
        int done = 0;
        for (int first = 0; first < hops.size(); first++) {
            if (first < done) {
                continue;
            }
            for (int s = 0; s < stops.size(); s++) {
                if (!isFrom(hops.get(first), stops.get(s))) {
                    continue;
                }
                List<Long> ways = new ArrayList<>();
                int at = s;
                int k = first;
                while (k < hops.size() && (k == first || hops.get(k).fromPos() == hops.get(k - 1).fromPos() + 1)) {
                    // the stop_position and the platform of a stop are two members
                    while (at + 1 < stops.size() && isFrom(hops.get(k), stops.get(at + 1))) {
                        at++;
                    }
                    if (at + 1 >= stops.size() || !isTo(hops.get(k), stops.get(at + 1))) {
                        break;
                    }
                    at++;
                    LearnedHops.join(ways, hops.get(k).wayIds());
                    k++;
                }
                if (k > first + 1 && !out.contains(ways)) {
                    out.add(ways);
                    done = Math.max(done, k);
                }
            }
        }
        return out;
    }

    private static boolean isFrom(Hop hop, String stop) {
        return stop.equals(hop.fromPlatform()) || stop.equals(hop.fromPosition());
    }

    private static boolean isTo(Hop hop, String stop) {
        return stop.equals(hop.toPlatform()) || stop.equals(hop.toPosition());
    }

    /** Returns where the path goes over the next ways of the route, as far as they come in the same order. */
    private static List<Meeting> meetings(List<Long> ids, List<RelationMember> members, List<Integer> ahead) {
        List<Meeting> out = new ArrayList<>();
        int from = 0;
        for (int member : ahead) {
            int k = ids.subList(from, ids.size()).indexOf(members.get(member).getWay().getUniqueId());
            if (k >= 0) {
                out.add(new Meeting(member, from + k));
                from += k + 1;
            }
        }
        return out;
    }

    private static int lengthTo(List<Long> ids, List<RelationMember> members, List<Integer> ahead, int target) {
        return meetings(ids, members, ahead).stream().filter(m -> m.member() == target).findFirst().orElseThrow().at();
    }

    private static LongStretch along(Relation route, DataSet data, List<RelationMember> members, Way white, Node exit,
            List<Integer> ahead, List<Long> ids, GpxGuide guide, boolean unloaded) {
        List<Meeting> meetings = meetings(ids, members, ahead);
        if (meetings.isEmpty()) {
            return null;
        }
        // as far as the ways can be taken
        List<Way> ways = new ArrayList<>();
        int usable = 0;
        Way previous = white;
        for (long id : ids) {
            Way way = data.getPrimitiveById(id, OsmPrimitiveType.WAY) instanceof Way w && !w.isIncomplete() ? w : null;
            if (way == null ? !unloaded || id <= 0 || (data.getPrimitiveById(id, OsmPrimitiveType.WAY) instanceof Way w && w.isDeleted())
                    : !isUsable(route, previous, way, guide) || (usable == 0 && !leaves(white, exit, way))) {
                break;
            }
            ways.add(way);
            previous = way;
            usable++;
        }
        // up to the last gap that it closes: from there on the route has the ways already
        Meeting last = null;
        int before = -1;
        for (Meeting meeting : meetings) {
            if (meeting.at() < usable && meeting.at() > before + 1) {
                last = meeting;
            }
            before = meeting.at();
        }
        if (last == null || last.member() == ahead.get(0)) {
            return null; // the only gap is the one before the next way of the route
        }
        int toNext = meetings.get(0).member() == ahead.get(0) ? meetings.get(0).at() : 0;
        List<Long> missing = new ArrayList<>();
        for (int k = 0; k <= last.at(); k++) {
            if (ways.get(k) == null) {
                missing.add(ids.get(k));
            }
        }
        return new LongStretch(missing.isEmpty() ? List.copyOf(ways.subList(0, last.at())) : List.of(), toNext, last.member(),
            new TreeSet<>(new PTAssistantPaintVisitor.RefTagComparator()), missing);
    }

    private static boolean isUsable(Relation route, Way previous, Way way, GpxGuide guide) {
        return way.isUsable() && way.getNodesCount() >= 2 && StopWayFinder.isWaySuitableForMode(route, way)
            && (previous == null || WayUtils.shareNode(previous, way))
            && (guide == null || guide.followShare(List.of(way)) >= StopLegConnector.FOLLOW_SHARE);
    }

    /** Returns whether the route can go on from the white way to {@code way}, and not back to where it came from. */
    private static boolean leaves(Way white, Node exit, Way way) {
        return exit == null || way.containsNode(exit)
            || white.getNodes().stream().anyMatch(n -> !white.isFirstLastNode(n) && way.containsNode(n));
    }

    /**
     * Returns the first ways of the path, up to the first place where the route could also go another way.
     *
     * @param path ways that join up
     * @param after the way that comes after the path
     */
    static List<Way> toNextIntersection(Relation route, List<Way> path, Way after) {
        for (int k = 0; k < path.size(); k++) {
            Way way = path.get(k);
            Way next = k + 1 < path.size() ? path.get(k + 1) : after;
            Set<Node> shared = new HashSet<>(way.getNodes());
            shared.retainAll(next.getNodes());
            if (shared.stream().anyMatch(node -> node.getParentWays().stream()
                    .anyMatch(w -> w != way && w != next && w.isUsable() && StopWayFinder.isWaySuitableForMode(route, w)))) {
                return path.subList(0, k + 1);
            }
        }
        return path;
    }
}
