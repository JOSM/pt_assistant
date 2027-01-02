// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;

/**
 * Finds the way a route serves a stop on, among the loaded ways that suit the route's mode: a way another route of
 * the same mode serving the stop uses, else a way through the stop's stop_position (also via its stop_area), else
 * the nearest suitable way within {@value #MAX_DISTANCE_METRES} m.
 */
public final class StopWayFinder {

    /** How far from the stop the nearest suitable way may be. */
    public static final double MAX_DISTANCE_METRES = 50.0;

    /** A way near a stop. */
    public record Candidate(Way way, double distanceMetres) {
    }

    private StopWayFinder() {
    }

    /** Two roads whose distances to a stop differ by less than this are about as near. */
    public static final double CLOSE_CALL_METRES = 8.0;

    /** Returns the way {@code route} most likely serves the stop on, or null. */
    public static Way find(Relation route, RelationMember stopMember) {
        return find(route, stopMember, true);
    }

    /**
     * Returns the way the stop is known to be served on: one that another route of the same mode serving this stop
     * uses, or one through its stop_position; null when the nearest road would be a guess.
     */
    public static Way certain(Relation route, RelationMember stopMember) {
        return find(route, stopMember, false);
    }

    /**
     * Returns whether a vehicle on the way cannot drive on at one of its ends: no other way that suits the route
     * joins there. Only said of ends inside the downloaded area; elsewhere the roads may just not be loaded.
     */
    public static boolean isDeadEnd(Relation route, Way way) {
        if (way == null || way.isClosed() || way.getNodesCount() < 2 || way.getDataSet() == null
                || way.getDataSet().getDataSourceArea() == null) {
            return false;
        }
        for (Node end : List.of(way.firstNode(), way.lastNode())) {
            if (end.isOutsideDownloadArea()) {
                continue;
            }
            boolean joined = end.getParentWays().stream()
                .anyMatch(other -> other != way && other.isUsable() && isWaySuitableForMode(route, other));
            if (!joined) {
                return true;
            }
        }
        return false;
    }

    /** Why the nearest road may not be the one a stop is served on. */
    public enum Doubt {
        /** The nearest road is a service road. */
        SERVICE_ROAD,
        /** The nearest road is a dead end. */
        DEAD_END,
        /** Another road is about as near. */
        CLOSE_CALL
    }

    /**
     * The road taken for a stop.
     *
     * @param way the road; null when there is none near
     * @param doubt why it is a guess, or null when it is the clear choice
     */
    public record Pick(Way way, Doubt doubt) {
    }

    /** Returns whether another route of the same mode as {@code route} has the way among its members. */
    public static boolean isUsedByOtherRoute(Relation route, Way way) {
        String mode = route.get("route");
        return way.getReferrers().stream().anyMatch(r -> r instanceof Relation other && other != route
            && !other.isDeleted() && other.hasTag("type", "route") && mode != null && other.hasTag("route", mode));
    }

    /**
     * Returns whether the way is closed to general traffic and open to the buses of {@code route}: a busway, or
     * {@code access}, {@code vehicle} or {@code motor_vehicle=no} with {@code bus} or {@code psv} allowed. Only said
     * for bus, coach and trolleybus routes.
     */
    public static boolean isReservedForMode(Relation route, Way way) {
        if (!route.hasTag("route", "bus", "coach", "trolleybus")) {
            return false;
        }
        if (way.hasTag("highway", "busway", "bus_guideway")) {
            return true;
        }
        boolean closed = way.hasTag("access", "no") || way.hasTag("vehicle", "no") || way.hasTag("motor_vehicle", "no");
        return closed && (way.hasTag("bus", "yes", "designated") || way.hasTag("psv", "yes", "designated"));
    }

    /**
     * Returns whether one way is where the other goes on: they meet end to end, and no other way that suits the route
     * joins there. A stop next to that place has both: a vehicle arrives on one and departs on the other.
     */
    public static boolean goesOnAs(Relation route, Way way, Way other) {
        if (way == other || way.isClosed() || other.isClosed() || way.getNodesCount() < 2 || other.getNodesCount() < 2) {
            return false;
        }
        for (Node end : List.of(way.firstNode(), way.lastNode())) {
            if (other.isFirstLastNode(end) && end.getParentWays().stream()
                    .allMatch(w -> w == way || w == other || !w.isUsable() || !isWaySuitableForMode(route, w))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the ways to compare to find out whether there is a doubt: of ways that go on as each other only the one
     * that comes first in the list. They all belong to the stop, so there is nothing to choose between them.
     */
    private static List<Candidate> withoutContinuations(Relation route, List<Candidate> near) {
        List<Candidate> out = new ArrayList<>();
        Set<Way> pieces = new LinkedHashSet<>();
        for (Candidate candidate : near) {
            if (pieces.contains(candidate.way())) {
                continue;
            }
            out.add(candidate);
            List<Way> road = new ArrayList<>(List.of(candidate.way()));
            for (int i = 0; i < road.size(); i++) {
                Way piece = road.get(i);
                near.stream().map(Candidate::way).filter(w -> !road.contains(w) && goesOnAs(route, piece, w)).toList()
                    .forEach(road::add);
            }
            pieces.addAll(road);
        }
        return out;
    }

    /**
     * Chooses the road for a stop among those near it, and says whether that is a guess.
     *
     * <p>Often it is plain which road it is: the stop_position is on it, it is the only road near that suits the
     * mode, it is closed to all traffic but buses (the nearest such road wins), or other routes of the same mode
     * run over it already (that road wins over a nearer one). It is a guess
     * when none of that holds and the nearest road is a dead end or a service road, or when two roads are about as
     * near, among those other routes use if there are any. Two ways that go on as each other near the stop
     * both belong to it: that is no doubt.
     *
     * @param near the roads near a stop, nearest first, as {@link #candidates} gives them
     */
    public static Pick pick(Relation route, List<Candidate> near) {
        List<Candidate> nearestFirst = withoutContinuations(route, near);
        if (nearestFirst.isEmpty()) {
            return new Pick(null, null);
        }
        Candidate best = nearestFirst.get(0);
        if (nearestFirst.size() == 1
                || (best.distanceMetres() == 0 && nearestFirst.get(1).distanceMetres() > 0)) {
            return new Pick(best.way(), null);
        }
        Candidate reserved = near.stream().filter(c -> isReservedForMode(route, c.way())).findFirst().orElse(null);
        if (reserved != null) {
            return new Pick(reserved.way(), null);
        }
        // another route can use only one of two ways that belong to the stop
        List<Candidate> used = withoutContinuations(route, near.stream().filter(c -> isUsedByOtherRoute(route, c.way())).toList());
        if (!used.isEmpty()) {
            boolean close = used.size() > 1
                && used.get(1).distanceMetres() - used.get(0).distanceMetres() < CLOSE_CALL_METRES;
            return new Pick(used.get(0).way(), close ? Doubt.CLOSE_CALL : null);
        }
        if (isDeadEnd(route, best.way())) {
            return new Pick(best.way(), Doubt.DEAD_END);
        }
        if (best.way().hasTag("highway", "service")) {
            return new Pick(best.way(), Doubt.SERVICE_ROAD);
        }
        return new Pick(best.way(), nearestFirst.get(1).distanceMetres() - best.distanceMetres() < CLOSE_CALL_METRES
            ? Doubt.CLOSE_CALL : null);
    }

    /**
     * Finds out why the road taken for a stop is a guess.
     *
     * @param nearestFirst the roads near a stop, as {@link #candidates} gives them
     * @return why the road taken for the stop is a guess, or null when it is the clear choice
     */
    public static Doubt doubt(Relation route, List<Candidate> nearestFirst) {
        return pick(route, nearestFirst).doubt();
    }

    private static Way find(Relation route, RelationMember stopMember, boolean nearestToo) {
        if (route == null || route.getDataSet() == null || stopMember == null) {
            return null;
        }
        DataSet dataSet = route.getDataSet();
        OsmPrimitive stopPrimitive = stopMember.getMember();
        if (stopPrimitive == null || !stopPrimitive.isUsable()) {
            return null;
        }
        Set<Node> stopNodes = stopNodes(stopMember);

        Set<OsmPrimitive> own = new LinkedHashSet<>();
        own.add(stopPrimitive);
        own.addAll(stopNodes);
        Set<OsmPrimitive> matchPrimitives = new LinkedHashSet<>(own);
        for (OsmPrimitive ref : stopPrimitive.getReferrers(true)) {
            if (ref instanceof Relation r && StopUtils.isStopArea(r)) {
                for (RelationMember areaMember : r.getMembers()) {
                    if (PTStop.isPTStop(areaMember)) {
                        matchPrimitives.add(areaMember.getMember());
                    }
                }
            }
        }

        LatLon stopCenter = center(stopPrimitive);

        // Prefer ways already used by other route relations of the same mode serving this stop, and only then those of
        // the ones serving another stop of its stop_area, which can be another bay.
        Way fromOther = wayOfOtherRoute(route, own, stopNodes, stopCenter);
        if (fromOther == null && matchPrimitives.size() > own.size()) {
            fromOther = wayOfOtherRoute(route, matchPrimitives, stopNodes, stopCenter);
        }
        if (fromOther != null) {
            return fromOther;
        }

        // Fallback: suitable ways through the stop_position node, or the nearest suitable way to the platform.
        for (Node node : stopNodes) {
            for (Way parent : node.getParentWays()) {
                if (parent.isUsable() && isWaySuitableForMode(route, parent)) {
                    return parent;
                }
            }
        }
        if (stopCenter == null || !nearestToo) {
            return null;
        }
        return pickNearestSuitableWay(route, dataSet.getWays(), stopNodes, stopCenter);
    }

    /** Returns the nearest way to the stop among those of the other routes of the same mode that serve one of the stops. */
    private static Way wayOfOtherRoute(Relation route, Set<OsmPrimitive> stops, Set<Node> stopNodes, LatLon stopCenter) {
        String mode = route.get("route");
        for (Relation other : route.getDataSet().getRelations()) {
            if (other.equals(route) || other.isIncomplete() || other.isDeleted()
                    || !other.hasTag("type", "route")
                    || (mode != null && !other.hasTag("route", mode))) {
                continue;
            }
            boolean sharesStop = other.getMembers().stream()
                    .anyMatch(m -> PTStop.isPTStop(m) && stops.contains(m.getMember()));
            if (!sharesStop) {
                continue;
            }
            Way fromOther = pickNearestSuitableWay(route, other.getMembers().stream()
                    .filter(m -> m.isWay() && !PTStop.isPTStop(m))
                    .map(RelationMember::getWay)
                    .toList(), stopNodes, stopCenter);
            if (fromOther != null) {
                return fromOther;
            }
        }
        return null;
    }

    /**
     * Returns the suitable ways within {@code radiusMetres} of the stop (ways through its stop_position count as
     * 0 m), nearest first.
     */
    public static List<Candidate> candidates(Relation route, RelationMember stopMember, double radiusMetres) {
        if (route == null || route.getDataSet() == null || stopMember == null || stopMember.getMember() == null) {
            return List.of();
        }
        Map<Way, Double> found = new LinkedHashMap<>();
        for (Node node : stopNodes(stopMember)) {
            for (Way parent : node.getParentWays()) {
                if (parent.isUsable() && isWaySuitableForMode(route, parent)) {
                    found.put(parent, 0.0);
                }
            }
        }
        LatLon center = center(stopMember.getMember());
        if (center != null) {
            for (Way way : route.getDataSet().getWays()) {
                if (found.containsKey(way) || !way.isUsable() || !isWaySuitableForMode(route, way)) {
                    continue;
                }
                double d = distanceMetres(center, way);
                if (d <= radiusMetres) {
                    found.put(way, d);
                }
            }
        }
        List<Candidate> out = new ArrayList<>();
        found.forEach((w, d) -> out.add(new Candidate(w, d)));
        out.sort(Comparator.comparingDouble(Candidate::distanceMetres).thenComparingLong(c -> c.way().getUniqueId()));
        return out;
    }

    /** Returns the stop_position node(s) of a stop member: itself, or those of the platform's stop_area. */
    static Set<Node> stopNodes(RelationMember stopMember) {
        Set<Node> stopNodes = new LinkedHashSet<>();
        OsmPrimitive stopPrimitive = stopMember.getMember();
        if (PTStop.isPTStopPosition(stopMember) && stopMember.isNode()) {
            stopNodes.add(stopMember.getNode());
        } else if (PTStop.isPTPlatform(stopMember)) {
            for (OsmPrimitive ref : stopPrimitive.getReferrers(true)) {
                if (ref instanceof Relation r && StopUtils.isStopArea(r)) {
                    for (RelationMember areaMember : r.getMembers()) {
                        if (PTStop.isPTStopPosition(areaMember) && areaMember.isNode()
                                && areaMember.getNode().isUsable()
                                && !StopUtils.isOfAnotherPlatform(areaMember.getNode(), stopPrimitive, r)) {
                            stopNodes.add(areaMember.getNode());
                        }
                    }
                }
            }
        }
        return stopNodes;
    }

    private static LatLon center(OsmPrimitive p) {
        if (p instanceof Node n) {
            return n.isLatLonKnown() ? n.getCoor() : null;
        }
        return p.getBBox().isValid() ? p.getBBox().getCenter() : null;
    }

    private static Way pickNearestSuitableWay(Relation relation, Collection<Way> ways, Set<Node> stopNodes,
            LatLon stopCenter) {
        Way best = null;
        double bestDist = MAX_DISTANCE_METRES;
        for (Way way : ways) {
            if (way == null || !way.isUsable() || !isWaySuitableForMode(relation, way)) {
                continue;
            }
            for (Node node : stopNodes) {
                if (way.containsNode(node)) {
                    return way;
                }
            }
            if (stopCenter != null) {
                double dist = distanceMetres(stopCenter, way);
                if (dist < bestDist) {
                    bestDist = dist;
                    best = way;
                }
            }
        }
        return best;
    }

    /** Returns the distance from {@code point} to the nearest segment of {@code way}, in metres. */
    public static double distanceMetres(LatLon point, Way way) {
        LatLon nearest = nearestPoint(point, way);
        return nearest == null ? Double.POSITIVE_INFINITY : point.greatCircleDistance(nearest);
    }

    /** Returns the point of {@code way} nearest to {@code point}, also between its nodes; null if it has no segment. */
    public static LatLon nearestPoint(LatLon point, Way way) {
        LatLon nearest = null;
        double best = Double.POSITIVE_INFINITY;
        List<Node> nodes = way.getNodes();
        double scale = Math.cos(Math.toRadians(point.lat()));
        for (int i = 1; i < nodes.size(); i++) {
            Node a = nodes.get(i - 1);
            Node b = nodes.get(i);
            if (!a.isLatLonKnown() || !b.isLatLonKnown()) {
                continue;
            }
            double dx = (b.lon() - a.lon()) * scale;
            double dy = b.lat() - a.lat();
            double lenSq = dx * dx + dy * dy;
            double t = lenSq == 0 ? 0
                    : Math.max(0, Math.min(1, ((point.lon() - a.lon()) * scale * dx + (point.lat() - a.lat()) * dy)
                        / lenSq));
            LatLon proj = new LatLon(a.lat() + t * (b.lat() - a.lat()), a.lon() + t * (b.lon() - a.lon()));
            double distance = point.greatCircleDistance(proj);
            if (distance < best) {
                best = distance;
                nearest = proj;
            }
        }
        return nearest;
    }

    /** Returns whether {@code way} can carry the mode of {@code relation} (bus, tram, train, …). */
    public static boolean isWaySuitableForMode(Relation relation, Way way) {
        return isWaySuitableForMode(relation.get("route"), way);
    }

    /** Returns whether {@code way} can carry {@code mode}, a value of {@code route=*} (bus, tram, train, …). */
    public static boolean isWaySuitableForMode(String mode, Way way) {
        if (is(mode, "bus", "coach", "share_taxi")) {
            return WayUtils.isSuitableFor(way, RouteUtils.vehicles(mode));
        }
        if (is(mode, "tram")) {
            return way.hasTag("railway", "tram") || way.hasTag("psv", "yes", "designated");
        }
        if (is(mode, "subway")) {
            return way.hasTag("railway", "subway");
        }
        if (is(mode, "light_rail")) {
            return way.hasTag("railway", "light_rail");
        }
        if (is(mode, "rail", "train")) {
            // trains run on railway=rail; there is no railway=train
            return way.hasTag("railway", "rail");
        }
        if (is(mode, "monorail")) {
            return way.hasTag("railway", "monorail");
        }
        if (is(mode, "trolleybus")) {
            return !way.hasTag("trolleybus", "no")
                && (WayUtils.isSuitableFor(way, RouteUtils.vehicles(mode)) || way.hasTag("trolley_wire", "yes"));
        }
        return false;
    }

    private static boolean is(String mode, String... values) {
        return mode != null && java.util.Arrays.asList(values).contains(mode);
    }

    /** Returns the Overpass filters selecting the ways that can carry {@code mode} (roughly; refined locally). */
    public static List<String> overpassWayFilters(String mode) {
        if (mode == null) {
            return List.of("[highway]", "[railway]");
        }
        return switch (mode) {
            case "tram" -> List.of("[railway=tram]", "[psv~\"^(yes|designated)$\"]");
            case "train" -> List.of("[railway=rail]");
            case "subway", "light_rail", "rail", "monorail" -> List.of("[railway=" + mode + "]");
            case "trolleybus" -> List.of("[highway]", "[trolley_wire=yes]");
            default -> List.of("[highway]");
        };
    }
}
