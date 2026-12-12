// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import java.util.function.ToIntFunction;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxGuide;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/** Ranks the available choices using the road network already loaded in JOSM. */
final class BusRouteChoiceRanking {
    private static final int SEARCH_LIMIT = 400;

    private BusRouteChoiceRanking() {
    }

    interface TurnAllowed {
        boolean test(Way from, Way to, Node via);
    }

    static List<Way> rank(Collection<Way> ways, Map<Way, Node> entries, Map<Way, Way> previewSources,
            Way target, Predicate<Way> suitable, TurnAllowed turnAllowed) {
        return rank(ways, entries, previewSources, target, suitable, turnAllowed, way -> Double.NaN);
    }

    /**
     * Ranks the choices; among choices that are equally reachable, those that follow the GPX track come first.
     *
     * @param gpxDeviation distance of a choice from the GPX track in metres, {@code NaN} when unknown
     */
    static List<Way> rank(Collection<Way> ways, Map<Way, Node> entries, Map<Way, Way> previewSources,
            Way target, Predicate<Way> suitable, TurnAllowed turnAllowed, ToDoubleFunction<Way> gpxDeviation) {
        return rank(ways, entries, previewSources, target, suitable, turnAllowed, gpxDeviation, way -> 0);
    }

    /**
     * Ranks the choices; among choices that are equally reachable, those that follow the GPX track in its
     * direction of travel come first, and those that go against it come last.
     *
     * @param gpxDeviation distance of a choice from the GPX track in metres, {@code NaN} when unknown
     * @param gpxDirection {@code 1} when a choice goes along the track, {@code -1} when it goes against it,
     *     {@code 0} when that is unknown
     */
    static List<Way> rank(Collection<Way> ways, Map<Way, Node> entries, Map<Way, Way> previewSources,
            Way target, Predicate<Way> suitable, TurnAllowed turnAllowed, ToDoubleFunction<Way> gpxDeviation,
            ToIntFunction<Way> gpxDirection) {
        List<Way> ranked = new ArrayList<>(ways);
        if (ranked.size() < 2) {
            return ranked;
        }
        Map<Way, Double> scores = new HashMap<>();
        for (Way way : ranked) {
            scores.put(way, score(way, entries.get(way), previewSources.getOrDefault(way, way), target,
                    suitable, turnAllowed));
        }
        Map<Way, Integer> gpxClasses = new HashMap<>();
        for (Way way : ranked) {
            gpxClasses.put(way, gpxClass(gpxDeviation.applyAsDouble(way), gpxDirection.applyAsInt(way)));
        }
        // the GPX track shows where the route goes, so a candidate along it comes before one that merely has a
        // proven connection; among those alike a proven connection beats an estimate, and an estimate beats a
        // candidate that cannot be entered at all, then the shorter ones come first
        ranked.sort(Comparator.<Way>comparingInt(gpxClasses::get)
                .thenComparingInt(way -> reachability(scores.get(way)))
                .thenComparingDouble(scores::get));
        return ranked;
    }

    private static int reachability(double score) {
        if (score < 0) {
            return 0;
        }
        return Double.isInfinite(score) ? 2 : 1;
    }

    /** 0: follows the track (in its direction), 1: nothing known or off the track, 2: goes against the track */
    private static int gpxClass(double deviation, int direction) {
        if (Double.isNaN(deviation) || deviation > GpxGuide.FOLLOW_THRESHOLD_METRES) {
            return 1;
        }
        return direction < 0 ? 2 : 0;
    }

    private static double score(Way choice, Node entry, Way source, Way target, Predicate<Way> suitable,
            TurnAllowed turnAllowed) {
        if (choice == target || source == target) {
            // the target itself, or the part of it that starts at the entry node (the two ways cross): turning
            // onto it reaches the target directly, so it beats any detour that merely ends up there
            return -1;
        }
        if (entry == null || !entry.isLatLonKnown() || !choice.containsNode(entry)) {
            return Double.POSITIVE_INFINITY;
        }
        int targetDirection = RouteUtils.isOnewayForPublicTransport(target);
        double initialEstimate = Double.POSITIVE_INFINITY;
        PriorityQueue<Step> pending = new PriorityQueue<>(Comparator.comparingDouble(step -> step.estimate));
        Map<Node, Map<Way, Double>> visited = new HashMap<>();
        if (choice.isFirstLastNode(entry) && !choice.isClosed()) {
            Node exit = entry.equals(choice.firstNode()) ? choice.lastNode() : choice.firstNode();
            double metres = exit.isLatLonKnown() ? choice.getLength() : Double.POSITIVE_INFINITY;
            int previousIndex = exit.equals(choice.firstNode()) ? 1 : choice.getNodesCount() - 2;
            initialEstimate = metres + distanceToTarget(exit, target, targetDirection);
            pending.add(new Step(exit, choice.getNode(previousIndex), source, metres, initialEstimate));
        } else {
            addNeighbours(pending, entry, null, source, choice, 0, target, targetDirection);
            if (!pending.isEmpty()) {
                initialEstimate = pending.peek().estimate;
            }
        }

        int expanded = 0;
        while (!pending.isEmpty() && expanded < SEARCH_LIMIT) {
            Step step = pending.remove();
            Map<Way, Double> previousCosts = visited.computeIfAbsent(step.node, node -> new HashMap<>());
            if (previousCosts.getOrDefault(step.way, Double.POSITIVE_INFINITY) <= step.metres) {
                continue;
            }
            previousCosts.put(step.way, step.metres);
            expanded++;
            if (canEnterTarget(step.node, target, targetDirection) && turnAllowed.test(step.way, target, step.node)) {
                // A proven connection always sorts ahead of an incomplete estimate.
                return -1 / (1 + step.metres);
            }
            for (Way next : step.node.getParentWays()) {
                if (next != target && next.isUsable() && suitable.test(next)
                        && (next == step.way || turnAllowed.test(step.way, next, step.node))) {
                    addNeighbours(pending, step.node, step.previous, next, next, step.metres, target, targetDirection);
                }
            }
        }
        return initialEstimate;
    }

    private static void addNeighbours(PriorityQueue<Step> pending, Node via, Node previous, Way source, Way geometry, double metres,
            Way target, int targetDirection) {
        int direction = RouteUtils.isOnewayForPublicTransport(geometry);
        List<Node> nodes = geometry.getNodes();
        for (int i = 0; i < nodes.size(); i++) {
            if (nodes.get(i).equals(via)) {
                if (direction >= 0 && i < nodes.size() - 1 && !nodes.get(i + 1).equals(previous)) {
                    addStep(pending, via, nodes.get(i + 1), source, metres, target, targetDirection);
                }
                if (direction <= 0 && i > 0 && !nodes.get(i - 1).equals(previous)) {
                    addStep(pending, via, nodes.get(i - 1), source, metres, target, targetDirection);
                }
            }
        }
    }

    private static void addStep(PriorityQueue<Step> pending, Node a, Node b, Way way, double metres,
            Way target, int direction) {
        if (b.isLatLonKnown()) {
            double length = metres + a.getCoor().greatCircleDistance(b.getCoor());
            pending.add(new Step(b, a, way, length, length + distanceToTarget(b, target, direction)));
        }
    }

    private static double distanceToTarget(Node node, Way target, int direction) {
        if (!node.isLatLonKnown() || target.getNodesCount() < 2) {
            return Double.POSITIVE_INFINITY;
        }
        List<Node> entrances = target.isClosed() ? target.getNodes() : List.of(target.firstNode(), target.lastNode());
        return entrances.stream().filter(entrance -> entrance.isLatLonKnown() && canEnterTarget(entrance, target, direction))
                .mapToDouble(entrance -> node.getCoor().greatCircleDistance(entrance.getCoor()))
                .min().orElse(Double.POSITIVE_INFINITY);
    }

    private static boolean canEnterTarget(Node node, Way target, int direction) {
        if (target.isClosed()) {
            return target.containsNode(node);
        }
        return (direction >= 0 && node.equals(target.firstNode())) || (direction <= 0 && node.equals(target.lastNode()));
    }

    private static final class Step {
        private final Node node;
        private final Node previous;
        private final Way way;
        private final double metres;
        private final double estimate;

        private Step(Node node, Node previous, Way way, double metres, double estimate) {
            this.node = node;
            this.previous = previous;
            this.way = way;
            this.metres = metres;
            this.estimate = estimate;
        }
    }
}
