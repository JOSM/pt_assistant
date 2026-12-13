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

    /** @return the way {@code route} most likely serves the stop on, or null */
    public static Way find(Relation route, RelationMember stopMember) {
        if (route == null || route.getDataSet() == null || stopMember == null) {
            return null;
        }
        DataSet dataSet = route.getDataSet();
        String routeMode = route.get("route");
        OsmPrimitive stopPrimitive = stopMember.getMember();
        if (stopPrimitive == null || !stopPrimitive.isUsable()) {
            return null;
        }
        Set<Node> stopNodes = stopNodes(stopMember);

        Set<OsmPrimitive> matchPrimitives = new LinkedHashSet<>();
        matchPrimitives.add(stopPrimitive);
        matchPrimitives.addAll(stopNodes);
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

        // Prefer ways already used by other route relations of the same mode serving this stop.
        for (Relation other : dataSet.getRelations()) {
            if (other.equals(route) || other.isIncomplete() || other.isDeleted()
                    || !other.hasTag("type", "route")
                    || (routeMode != null && !other.hasTag("route", routeMode))) {
                continue;
            }
            boolean sharesStop = other.getMembers().stream()
                    .anyMatch(m -> PTStop.isPTStop(m) && matchPrimitives.contains(m.getMember()));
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

        // Fallback: suitable ways through the stop_position node, or the nearest suitable way to the platform.
        for (Node node : stopNodes) {
            for (Way parent : node.getParentWays()) {
                if (parent.isUsable() && isWaySuitableForMode(route, parent)) {
                    return parent;
                }
            }
        }
        if (stopCenter == null) {
            return null;
        }
        return pickNearestSuitableWay(route, dataSet.getWays(), stopNodes, stopCenter);
    }

    /**
     * @return the suitable ways within {@code radiusMetres} of the stop (ways through its stop_position count as
     * 0 m), nearest first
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

    /** @return the stop_position node(s) of a stop member: itself, or those of the platform's stop_area */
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
                                && areaMember.getNode().isUsable()) {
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

    /** @return the distance from {@code point} to the nearest segment of {@code way}, in metres */
    public static double distanceMetres(LatLon point, Way way) {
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
            best = Math.min(best, point.greatCircleDistance(proj));
        }
        return best;
    }

    /** @return whether {@code way} can carry the mode of {@code relation} (bus, tram, train, …) */
    public static boolean isWaySuitableForMode(Relation relation, Way way) {
        return isWaySuitableForMode(relation.get("route"), way);
    }

    /** @return whether {@code way} can carry {@code mode}, a value of {@code route=*} (bus, tram, train, …) */
    public static boolean isWaySuitableForMode(String mode, Way way) {
        if (is(mode, "bus", "coach", "share_taxi")) {
            return WayUtils.isSuitableForBuses(way);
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
                && (WayUtils.isSuitableForBuses(way)
                    || way.hasTag("trolley_wire", "yes")
                    || way.hasTag("trolleybus", "yes", "designated")
                    || way.hasTag("psv", "yes", "designated"));
        }
        return false;
    }

    private static boolean is(String mode, String... values) {
        return mode != null && java.util.Arrays.asList(values).contains(mode);
    }

    /** @return the Overpass filters selecting the ways that can carry {@code mode} (roughly; refined locally) */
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
