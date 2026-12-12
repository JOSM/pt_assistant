// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.network.DirectedWay;
import org.openstreetmap.josm.plugins.pt_assistant.network.StopVisit;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.plugins.pt_assistant.network.TripWay;

/**
 * Puts the ways found for stops that are not on a route's path into the route at their place: next to a way of the
 * path between the neighbouring placed stops that the new way touches. A way that touches none of them goes at the
 * end of the ways, in stop order.
 */
public final class UnplacedStopWays {

    /**
     * @param members the route's new members
     * @param inPlace ways put next to a way they touch
     * @param atEnd ways appended after the last way
     * @param alreadyInRoute ways that already were members
     */
    public record Result(List<RelationMember> members, List<Way> inPlace, List<Way> atEnd, List<Way> alreadyInRoute) {
    }

    private UnplacedStopWays() {
    }

    /**
     * @param trip the route's trip, built from its current members
     * @param found per unplaced visit of {@code trip}, the way found for it (visits without a way are left out)
     */
    public static Result plan(Relation route, Trip trip, Map<StopVisit, Way> found) {
        List<RelationMember> members = route.getMembers();
        Set<Way> inRoute = new HashSet<>();
        for (RelationMember m : members) {
            if (m.isWay()) {
                inRoute.add(m.getWay());
            }
        }
        Map<Integer, List<Way>> before = new HashMap<>();
        Map<Integer, List<Way>> after = new HashMap<>();
        List<Way> inPlace = new ArrayList<>();
        List<Way> atEnd = new ArrayList<>();
        Set<Way> already = new LinkedHashSet<>();
        Set<Way> added = new HashSet<>();

        List<StopVisit> visits = trip.visits();
        List<TripWay> ways = trip.ways();
        for (int p = 0; p < visits.size(); p++) {
            StopVisit visit = visits.get(p);
            Way way = found.get(visit);
            if (way == null || visit.placed()) {
                continue;
            }
            if (inRoute.contains(way)) {
                already.add(way);
                continue;
            }
            if (!added.add(way)) {
                continue;
            }
            int lo = 0;
            int hi = ways.size() - 1;
            boolean beforeAllPlaced = true;
            for (int q = p - 1; q >= 0; q--) {
                if (visits.get(q).placed()) {
                    lo = visits.get(q).wayIndex();
                    beforeAllPlaced = false;
                    break;
                }
            }
            for (int q = p + 1; q < visits.size(); q++) {
                if (visits.get(q).placed()) {
                    hi = visits.get(q).wayIndex();
                    break;
                }
            }
            boolean placedIt = false;
            for (int k = lo; k <= hi && k < ways.size(); k++) {
                TripWay tw = ways.get(k);
                Touch touch = touch(tw.way(), way, beforeAllPlaced);
                if (touch == Touch.NONE) {
                    continue;
                }
                (touch == Touch.ENTRY ? before : after).computeIfAbsent(tw.memberIndex(), x -> new ArrayList<>())
                    .add(way);
                inPlace.add(way);
                placedIt = true;
                break;
            }
            if (!placedIt) {
                atEnd.add(way);
            }
        }

        List<RelationMember> out = new ArrayList<>(members.size() + inPlace.size() + atEnd.size());
        for (int i = 0; i < members.size(); i++) {
            for (Way w : before.getOrDefault(i, List.of())) {
                out.add(new RelationMember("", w));
            }
            out.add(members.get(i));
            for (Way w : after.getOrDefault(i, List.of())) {
                out.add(new RelationMember("", w));
            }
        }
        if (!atEnd.isEmpty()) {
            out = RouteMemberWriter.insertWays(out, -1, atEnd);
        }
        return new Result(out, List.copyOf(inPlace), List.copyOf(atEnd), List.copyOf(already));
    }

    private enum Touch { NONE, ENTRY, LATER }

    /**
     * @param stopComesFirst whether the stop lies before every placed stop: decides the side when the direction of
     * travel on the path way is unknown (e.g. a route of one way)
     * @return whether {@code way} touches the path way only where the trip enters it, or further on
     */
    private static Touch touch(DirectedWay pathWay, Way way, boolean stopComesFirst) {
        if (!pathWay.known()) {
            boolean touches = pathWay.way().getNodes().stream().anyMatch(way::containsNode);
            return !touches ? Touch.NONE : stopComesFirst ? Touch.ENTRY : Touch.LATER;
        }
        List<Node> nodes = pathWay.nodes();
        boolean entry = false;
        for (int i = 0; i < nodes.size(); i++) {
            if (way.containsNode(nodes.get(i))) {
                if (i > 0) {
                    return Touch.LATER;
                }
                entry = true;
            }
        }
        return entry ? Touch.ENTRY : Touch.NONE;
    }
}
