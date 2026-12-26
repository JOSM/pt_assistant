// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import java.awt.geom.Area;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.TrackRoads;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxGuide;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.plugins.pt_assistant.network.StopVisit;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;

/**
 * Finds the ways next to the stops of a route that are not at any of its ways yet, and where they go among its members.
 * The members need not be the ones the relation has now.
 */
final class WaysAtStops {

    /** How far from a stop its way may be. */
    static final double METRES = 30;

    /**
     * The ways that were found.
     *
     * @param members the members with the ways among them
     * @param added the ways, in the order in which they are among the members
     * @param guesses how many of them are a guess, as there is more than one way near the stop
     * @param without how many stops have no suitable way near them
     */
    record Result(List<RelationMember> members, List<Way> added, int guesses, int without) {
    }

    private WaysAtStops() {
    }

    /**
     * Returns where the ways still have to be downloaded: at the stops for which the way is not known for certain, and
     * that are not in a downloaded area.
     *
     * @param route the route, which is in the data
     * @param members its members, as they are or as they will be
     * @param stops the members that are a stop without a way; those of one stop together
     */
    static List<LatLon> toDownload(Relation route, List<RelationMember> members, Collection<List<Integer>> stops) {
        Area done = route.getDataSet().getDataSourceArea();
        List<LatLon> points = new ArrayList<>();
        for (List<Integer> stop : stops) {
            if (stop.stream().anyMatch(i -> StopWayFinder.certain(route, members.get(i)) != null)) {
                continue;
            }
            for (int i : stop) {
                OsmPrimitive p = members.get(i).getMember();
                if (!p.isUsable() || !p.getBBox().isValid()) {
                    continue;
                }
                LatLon at = p.getBBox().getCenter();
                if (done == null || !done.contains(GeometryUtils.bboxAround(at, METRES).toRectangle())) {
                    points.add(at);
                }
            }
        }
        return points;
    }

    /**
     * Finds the ways among the loaded ones.
     *
     * @param route the route, which is in the data
     * @param members its members, as they are or as they will be
     * @param stops the members that are a stop without a way; those of one stop together
     * @param guide the GPX track of the route, or null
     */
    static Result find(Relation route, List<RelationMember> members, Collection<List<Integer>> stops, GpxGuide guide) {
        Map<List<Integer>, Way> found = new LinkedHashMap<>();
        int guesses = 0;
        int without = 0;
        for (List<Integer> stop : stops) {
            StopWayFinder.Pick pick = wayOf(route, stop.stream().map(members::get).toList(), guide);
            if (pick.way() == null) {
                without++;
            } else {
                found.put(stop, pick.way());
                guesses += pick.doubt() == null ? 0 : 1;
            }
        }
        List<RelationMember> placed = place(route, members, found);
        Set<OsmPrimitive> old = new HashSet<>();
        members.forEach(m -> old.add(m.getMember()));
        List<Way> added = placed.stream().filter(m -> m.isWay() && !old.contains(m.getMember())).map(RelationMember::getWay).toList();
        return new Result(placed, added, guesses, without);
    }

    private static StopWayFinder.Pick wayOf(Relation route, List<RelationMember> stop, GpxGuide guide) {
        for (RelationMember member : stop) {
            Way certain = StopWayFinder.certain(route, member);
            if (certain != null) {
                return new StopWayFinder.Pick(certain, null);
            }
        }
        StopWayFinder.Pick guess = new StopWayFinder.Pick(null, null);
        for (RelationMember member : stop) {
            StopWayFinder.Pick pick = TrackRoads.pick(route, guide, member, METRES);
            if (pick.way() != null && pick.doubt() == null) {
                return pick;
            } else if (guess.way() == null) {
                guess = pick;
            }
        }
        return guess;
    }

    private static List<RelationMember> place(Relation route, List<RelationMember> members, Map<List<Integer>, Way> found) {
        // a route that is not in the data, so that nothing of the real one is changed
        Relation copy = new Relation();
        copy.setKeys(route.getKeys());
        copy.setMembers(members);
        Trip trip = PtNetwork.build(List.of(copy)).trip(copy);
        if (trip == null || trip.ways().isEmpty()) {
            // no ways yet: they come in the order of the stops
            return RouteMemberWriter.insertWays(members, -1, found.values().stream().distinct().toList());
        }
        Map<StopVisit, Way> visits = new HashMap<>();
        for (StopVisit visit : trip.visits()) {
            found.forEach((stop, way) -> {
                if (stop.contains(visit.memberIndex())) {
                    visits.put(visit, way);
                }
            });
        }
        return UnplacedStopWays.plan(copy, trip, visits).members();
    }
}
