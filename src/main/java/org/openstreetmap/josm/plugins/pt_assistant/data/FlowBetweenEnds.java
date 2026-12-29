// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;

/**
 * Tells which way along the roads of a route leads from its one end to the other, also where the ways are not in order,
 * or where each direction has a road of its own. The roads are taken as wires, with a current from the one end to the
 * other: it goes the same way along both sides of a loop on the way, and there is none in a dead end.
 */
final class FlowBetweenEnds {

    /** Less of the current than this is none; more than rounding makes of nothing. */
    private static final double NONE = 1e-6;

    /** Loose ends that are not farther apart than this, in metres, can be a gap in a loop. */
    private static final double GAP = 300;
    /** They are, if it is this many times as far along the roads. */
    private static final double DETOUR = 4;

    /** The metres between nodes that are next to each other. */
    private final Map<Node, Map<Node, Double>> roads = new LinkedHashMap<>();
    private final Map<Node, Double> potential = new HashMap<>();
    private double total;

    /**
     * Prepares the network. Where there are gaps, the pieces are connected at the nodes closest to each other.
     *
     * @param ways the ways of a route, with all their nodes
     * @param missing roads that the route takes too
     */
    FlowBetweenEnds(Collection<Way> ways, Collection<MissingRoads.Stretch> missing) {
        Set<Node> ends = new HashSet<>();
        for (Way way : ways) {
            List<Node> nodes = way.getNodes();
            for (int i = 1; i < nodes.size(); i++) {
                connect(nodes.get(i - 1), nodes.get(i));
            }
            ends.add(way.firstNode());
            ends.add(way.lastNode());
        }
        for (MissingRoads.Stretch road : missing) {
            connect(road.a(), road.b());
            ends.add(road.a());
            ends.add(road.b());
        }
        connectPieces(ends);
        closeLoops(ends);
    }

    private void connect(Node a, Node b) {
        if (a != b) {
            double metres = Math.max(0.01, a.greatCircleDistance(b));
            roads.computeIfAbsent(a, n -> new LinkedHashMap<>()).merge(b, metres, Math::min);
            roads.computeIfAbsent(b, n -> new LinkedHashMap<>()).merge(a, metres, Math::min);
        }
    }

    private void connectPieces(Set<Node> ends) {
        List<List<Node>> pieces = new ArrayList<>();
        Set<Node> seen = new HashSet<>();
        for (Node start : roads.keySet()) {
            if (seen.add(start)) {
                List<Node> piece = new ArrayList<>();
                Deque<Node> next = new ArrayDeque<>(List.of(start));
                while (!next.isEmpty()) {
                    Node node = next.remove();
                    if (ends.contains(node)) {
                        piece.add(node);
                    }
                    roads.get(node).keySet().stream().filter(seen::add).forEach(next::add);
                }
                pieces.add(piece);
            }
        }
        if (pieces.isEmpty()) {
            return;
        }
        List<Node> connected = new ArrayList<>(pieces.remove(0));
        while (!pieces.isEmpty()) {
            Node from = null;
            Node to = null;
            List<Node> nearest = null;
            double least = Double.POSITIVE_INFINITY;
            for (List<Node> piece : pieces) {
                for (Node b : piece) {
                    for (Node a : connected) {
                        double metres = a.greatCircleDistance(b);
                        if (metres < least) {
                            least = metres;
                            from = a;
                            to = b;
                            nearest = piece;
                        }
                    }
                }
            }
            if (nearest == null) {
                return;
            }
            connect(from, to);
            connected.addAll(nearest);
            pieces.remove(nearest);
        }
    }

    /** Closes gaps in loops: two loose ends that are close to each other, but far apart along the roads. */
    private void closeLoops(Set<Node> ends) {
        List<Node> loose = ends.stream().filter(n -> roads.containsKey(n) && roads.get(n).size() == 1).toList();
        for (Node a : loose) {
            Node b = loose.stream().filter(n -> n != a && a.greatCircleDistance(n) <= GAP)
                .min(Comparator.comparingDouble(a::greatCircleDistance)).orElse(null);
            if (b != null && roads.get(a).size() == 1 && roads.get(b).size() == 1
                    && distancesFrom(a).get(b) > DETOUR * a.greatCircleDistance(b)) {
                connect(a, b);
            }
        }
    }

    /**
     * Returns how far the nodes are along the roads.
     *
     * @param start a node of the ways
     * @return the metres to each node
     */
    Map<Node, Double> distancesFrom(Node start) {
        record Reached(Node node, double metres) {
        }
        Map<Node, Double> found = new HashMap<>();
        PriorityQueue<Reached> queue = new PriorityQueue<>(Comparator.comparingDouble(Reached::metres));
        queue.add(new Reached(start, 0));
        while (!queue.isEmpty()) {
            Reached at = queue.remove();
            if (found.putIfAbsent(at.node, at.metres) == null) {
                roads.getOrDefault(at.node, Map.of()).forEach((next, metres) -> {
                    if (!found.containsKey(next)) {
                        queue.add(new Reached(next, at.metres + metres));
                    }
                });
            }
        }
        return found;
    }

    /**
     * Lets the current run. The nodes are taken out one by one, those with the fewest neighbours first, and their
     * neighbours are connected instead. The potential then follows in the opposite order.
     *
     * @param from the node where the route starts
     * @param to the node where it ends
     */
    void run(Node from, Node to) {
        record Waiting(Node node, int neighbours) {
        }
        Map<Node, Map<Node, Double>> left = new HashMap<>();
        PriorityQueue<Waiting> queue = new PriorityQueue<>(Comparator.comparingInt(Waiting::neighbours));
        roads.forEach((node, next) -> {
            Map<Node, Double> conductance = new LinkedHashMap<>();
            next.forEach((n, metres) -> conductance.put(n, 1 / metres));
            left.put(node, conductance);
            queue.add(new Waiting(node, next.size()));
        });
        List<Node> order = new ArrayList<>();
        Map<Node, Map<Node, Double>> removed = new HashMap<>();
        while (!queue.isEmpty()) {
            Waiting first = queue.remove();
            Map<Node, Double> next = left.get(first.node);
            if (first.node == from || first.node == to || next == null || next.size() != first.neighbours) {
                continue;
            }
            left.remove(first.node);
            order.add(first.node);
            removed.put(first.node, next);
            double sum = next.values().stream().mapToDouble(Double::doubleValue).sum();
            for (Map.Entry<Node, Double> a : next.entrySet()) {
                Map<Node, Double> own = left.get(a.getKey());
                own.remove(first.node);
                next.forEach((b, conductance) -> {
                    if (b != a.getKey()) {
                        own.merge(b, a.getValue() * conductance / sum, Double::sum);
                    }
                });
                queue.add(new Waiting(a.getKey(), own.size()));
            }
        }
        potential.clear();
        potential.put(from, 1.0);
        potential.put(to, 0.0);
        for (int i = order.size() - 1; i >= 0; i--) {
            double sum = 0;
            double weighted = 0;
            for (Map.Entry<Node, Double> e : removed.get(order.get(i)).entrySet()) {
                sum += e.getValue();
                weighted += e.getValue() * potential.get(e.getKey());
            }
            potential.put(order.get(i), weighted / sum);
        }
        total = left.get(from).getOrDefault(to, 0.0);
    }

    /**
     * Returns which way the current goes between two nodes that are next to each other in a way.
     *
     * @param a a node
     * @param b the next node
     * @return 1 from a to b, -1 from b to a, 0 if there is no current
     */
    int between(Node a, Node b) {
        Double metres = roads.getOrDefault(a, Map.of()).get(b);
        if (metres == null) {
            return 0;
        }
        double part = (potential.get(a) - potential.get(b)) / metres / total;
        return Math.abs(part) < NONE ? 0 : part > 0 ? 1 : -1;
    }

    /**
     * Returns how far along the route a node is.
     *
     * @param node a node of the ways
     * @return 0 where the route starts, 1 where it ends; a dead end is as far as the place where it leaves the route
     */
    double progress(Node node) {
        return 1 - potential.getOrDefault(node, 0.0);
    }
}
