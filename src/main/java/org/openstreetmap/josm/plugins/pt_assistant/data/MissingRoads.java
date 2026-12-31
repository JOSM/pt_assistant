// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/**
 * Finds how a route goes to the stops that none of its ways pass, over the roads that are downloaded: from the ways of
 * the route to the closest of these stops, from there to the next one, and so on until the other ways of the route.
 */
final class MissingRoads {

    /** A road that is farther from a stop than this, in metres, is not the one it is at. */
    private static final double FAR = 60;
    /** A stop is served by what was found if it is not farther from it than this, in metres: also across a wide road. */
    private static final double PASSED = 30;
    /** The next stop is not farther than this, in metres along the roads. */
    private static final double NEXT = 3000;

    /** A part of a road between two nodes that are next to each other. */
    record Stretch(Way way, Node a, Node b) {
    }

    private record Reached(Node node, double metres, Node before, Way way) {
    }

    private final List<Stretch> found = new ArrayList<>();
    /** The stops that are not reached yet, with the nodes of the road that they are at. */
    private final Map<OsmPrimitive, Set<Node>> waiting = new LinkedHashMap<>();
    private final List<Set<Node>> pieces;

    private MissingRoads(Collection<Way> ways) {
        pieces = pieces(ways);
    }

    /**
     * Finds the roads that a route needs to pass some stops.
     *
     * @param ways the ways of the route
     * @param stops the stops that they do not pass
     * @return the parts of roads that are missing; empty if the roads at the stops are not downloaded
     */
    static List<Stretch> find(Collection<Way> ways, Collection<OsmPrimitive> stops) {
        MissingRoads missing = new MissingRoads(ways);
        for (OsmPrimitive stop : stops) {
            Stretch road = roadAt(stop);
            if (road != null) {
                missing.waiting.put(stop, Set.of(road.a, road.b));
            }
        }
        while (!missing.waiting.isEmpty() && !missing.pieces.isEmpty()) {
            missing.growFrom(missing.pieces.remove(0));
        }
        return missing.found;
    }

    /** Returns the nodes of the ways, those that are connected together. */
    private static List<Set<Node>> pieces(Collection<Way> ways) {
        List<Set<Node>> pieces = new ArrayList<>();
        for (Way way : ways) {
            Set<Node> piece = new HashSet<>(way.getNodes());
            pieces.removeIf(other -> {
                boolean same = way.getNodes().stream().anyMatch(other::contains);
                if (same) {
                    piece.addAll(other);
                }
                return same;
            });
            pieces.add(piece);
        }
        return pieces;
    }

    private static Stretch roadAt(OsmPrimitive stop) {
        DataSet ds = stop.getDataSet();
        LatLon at = stop.isUsable() ? GeometryUtils.primitiveCenter(stop) : null;
        if (ds == null || at == null) {
            return null;
        }
        double lat = FAR / 111_000;
        double lon = lat / Math.max(0.01, Math.cos(Math.toRadians(at.lat())));
        Stretch best = null;
        double least = FAR;
        for (Way way : ds.searchWays(new BBox(at.lon() - lon, at.lat() - lat, at.lon() + lon, at.lat() + lat))) {
            if (isRoad(way)) {
                for (int i = 1; i < way.getNodesCount(); i++) {
                    Stretch road = new Stretch(way, way.getNode(i - 1), way.getNode(i));
                    double metres = metres(road, at);
                    if (metres < least) {
                        least = metres;
                        best = road;
                    }
                }
            }
        }
        return best;
    }

    private static boolean isRoad(Way way) {
        return way.isUsable() && !way.hasIncompleteNodes() && RouteUtils.isWaySuitableForBuses(way);
    }

    private static double metres(Stretch road, LatLon at) {
        return GeometryUtils.segmentMetres(at, road.a.getCoor(), road.b.getCoor());
    }

    private void growFrom(Set<Node> reached) {
        boolean grown = false;
        while (!waiting.isEmpty() || (grown && !pieces.isEmpty())) {
            Set<Node> goals = new LinkedHashSet<>();
            waiting.values().forEach(goals::addAll);
            pieces.forEach(goals::addAll);
            List<Stretch> path = pathToClosest(reached, goals);
            if (path == null) {
                return;
            }
            grown = true;
            found.addAll(path);
            path.forEach(road -> reached.addAll(List.of(road.a, road.b)));
            pieces.removeIf(piece -> {
                boolean arrived = piece.stream().anyMatch(reached::contains);
                if (arrived) {
                    reached.addAll(piece);
                }
                return arrived;
            });
            waiting.entrySet().removeIf(stop -> stop.getValue().stream().anyMatch(reached::contains)
                || path.stream().anyMatch(road -> metres(road, GeometryUtils.primitiveCenter(stop.getKey())) <= PASSED));
        }
    }

    /** Returns the shortest way over the roads to one of the goals; empty if that is reached already, null if there is none. */
    private static List<Stretch> pathToClosest(Set<Node> from, Set<Node> goals) {
        Map<Node, Reached> known = new HashMap<>();
        PriorityQueue<Reached> queue = new PriorityQueue<>(Comparator.comparingDouble(Reached::metres));
        from.forEach(node -> queue.add(new Reached(node, 0, null, null)));
        while (!queue.isEmpty()) {
            Reached at = queue.remove();
            if (at.metres > NEXT) {
                return null;
            }
            if (known.putIfAbsent(at.node, at) != null) {
                continue;
            }
            if (goals.contains(at.node)) {
                List<Stretch> path = new ArrayList<>();
                for (Reached r = at; r.before != null; r = known.get(r.before)) {
                    path.add(new Stretch(r.way, r.before, r.node));
                }
                return path;
            }
            for (Way way : at.node.getParentWays()) {
                if (isRoad(way)) {
                    for (Node next : way.getNeighbours(at.node)) {
                        if (!known.containsKey(next)) {
                            queue.add(new Reached(next, at.metres + at.node.greatCircleDistance(next), at.node, way));
                        }
                    }
                }
            }
        }
        return null;
    }
}
