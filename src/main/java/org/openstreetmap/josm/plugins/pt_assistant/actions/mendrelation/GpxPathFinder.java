// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.function.BiFunction;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxGuide;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;

/**
 * Dijkstra road-graph search that follows a {@link GpxGuide} track from a route gap's exit node to the target way,
 * passing intermediate stops in order and producing split-span preview ways where the track leaves a road mid-way.
 */
final class GpxPathFinder {

    private static final int GPX_SEARCH_LIMIT = 20_000;
    /** Roads further than this from the GPX track are not considered at all. */
    private static final double GPX_CORRIDOR_METRES = 3 * GpxGuide.FOLLOW_THRESHOLD_METRES;
    /** Moving this far back along the track counts as going against it. */
    private static final double GPX_BACKWARD_METRES = 30;
    /** A stop counts as passed when the path comes this close to it. */
    private static final double GPX_STOP_REACH_METRES = 35;

    private static final class GpxStep {
        private final Node node;
        private final Way way;
        private final Node from;
        private final double cost;
        private final GpxStep previous;
        /** How many of the stops that have to be passed have been passed. */
        private final int stage;

        private GpxStep(Node node, Way way, Node from, double cost, GpxStep previous, int stage) {
            this.node = node;
            this.way = way;
            this.from = from;
            this.cost = cost;
            this.previous = previous;
            this.stage = stage;
        }
    }

    /**
     * What a step of the search has passed of the stops, besides where it is.
     *
     * @param node the node the step has reached
     * @param way the way the step reached the node along
     * @param stage how many of the stops that have to be passed have been passed
     */
    private record GpxKey(Node node, Way way, int stage) {
    }

    private GpxPathFinder() {
    }

    /**
     * Follows the GPX track from {@code exit} over the loaded roads to {@code target}: the cheapest way along the
     * roads that lie on the track and are driven in its direction. Roads are split where the track leaves them.
     */
    static List<Way> findGpxPath(
        GpxGuide gpxGuide,
        Relation relation,
        List<RelationMember> members,
        int currentIndex,
        Way start,
        Node exit,
        Way target,
        Map<Way, ?> waysAlreadyPresent,
        Map<Way, Way> previewSources,
        BiFunction<Way, Node, List<Way>> enterTargetAt
    ) {
        if (gpxGuide == null || target == null || exit == null || !exit.isLatLonKnown() || start == null
                || !start.isUsable()) {
            return Collections.emptyList();
        }
        // the stops listed between the two members have to be passed on the way, but the track alone is good enough
        // when it cannot be done (a stop on the other side of a dual carriageway, say)
        List<LatLon> stops = stopsBetweenMembers(members, currentIndex, start, target);
        List<Way> path = stops.isEmpty() ? Collections.emptyList()
            : searchGpxPath(gpxGuide, relation, start, exit, target, stops, waysAlreadyPresent, previewSources, enterTargetAt);
        return path.isEmpty()
            ? searchGpxPath(gpxGuide, relation, start, exit, target, Collections.emptyList(), waysAlreadyPresent, previewSources, enterTargetAt)
            : path;
    }

    /** Returns the distance in metres from {@code point} to the stretch {@code a}-{@code b}. */
    static double distanceToSegment(LatLon point, LatLon a, LatLon b) {
        double metresPerDegree = GeometryUtils.METRES_PER_DEGREE_LAT;
        double lonScale = Math.cos(Math.toRadians(point.lat())) * metresPerDegree;
        double ax = (a.lon() - point.lon()) * lonScale;
        double ay = (a.lat() - point.lat()) * metresPerDegree;
        double bx = (b.lon() - point.lon()) * lonScale;
        double by = (b.lat() - point.lat()) * metresPerDegree;
        double dx = bx - ax;
        double dy = by - ay;
        double lengthSquared = dx * dx + dy * dy;
        double t = lengthSquared == 0 ? 0 : Math.max(0, Math.min(1, -(ax * dx + ay * dy) / lengthSquared));
        return Math.hypot(ax + t * dx, ay + t * dy);
    }

    /** The positions of the stops that the relation lists after {@code start} and before {@code target}. */
    private static List<LatLon> stopsBetweenMembers(List<RelationMember> members, int currentIndex, Way start, Way target) {
        List<LatLon> stops = new ArrayList<>();
        if (members == null || currentIndex < 0 || currentIndex >= members.size()
                || members.get(currentIndex).getWay() != start) {
            return stops;
        }
        for (int i = currentIndex + 1; i < members.size() && members.get(i).getMember() != target; i++) {
            RelationMember member = members.get(i);
            if (!PTStop.isPTStop(member) && !member.hasRole("platform", "platform_entry_only", "platform_exit_only",
                    "stop", "stop_entry_only", "stop_exit_only")) {
                continue;
            }
            OsmPrimitive primitive = member.getMember();
            if (primitive == null || !primitive.isUsable()) {
                continue;
            }
            LatLon position = GeometryUtils.primitiveCenter(primitive);
            if (position != null) {
                stops.add(position);
            }
        }
        return stops;
    }

    private static List<Way> searchGpxPath(
        GpxGuide gpxGuide,
        Relation relation,
        Way start,
        Node exit,
        Way target,
        List<LatLon> stops,
        Map<Way, ?> waysAlreadyPresent,
        Map<Way, Way> previewSources,
        BiFunction<Way, Node, List<Way>> enterTargetAt
    ) {
        PriorityQueue<GpxStep> queue = new PriorityQueue<>(Comparator.comparingDouble(step -> step.cost));
        Map<GpxKey, Double> visited = new HashMap<>();
        queue.add(new GpxStep(exit, start, null, 0, null, 0));
        int expanded = 0;
        while (!queue.isEmpty() && expanded < GPX_SEARCH_LIMIT) {
            GpxStep step = queue.remove();
            GpxKey key = new GpxKey(step.node, step.way, step.stage);
            if (visited.getOrDefault(key, Double.POSITIVE_INFINITY) <= step.cost) {
                continue;
            }
            visited.put(key, step.cost);
            expanded++;
            if (step.way != start && step.stage == stops.size() && target.containsNode(step.node)
                    && PublicTransportMendRelationAction.violatedRestriction(relation, target, step.way, step.node) == null) {
                List<Way> end = enterTargetAt.apply(target, step.node);
                if (end != null) {
                    List<Way> path = gpxSpans(step, previewSources);
                    path.addAll(end);
                    return path;
                }
            }
            for (Way candidate : step.node.getParentWays()) {
                if (candidate == target || candidate == start || !isGpxRoad(relation, candidate)
                        || waysAlreadyPresent.containsKey(candidate)
                        || (candidate != step.way
                            && PublicTransportMendRelationAction.violatedRestriction(relation, candidate, step.way, step.node) != null)) {
                    continue;
                }
                if (candidate != step.way && ((WayUtils.isPartOfSplitRoundAbout(step.way) && !step.way.isFirstLastNode(step.node))
                        || (WayUtils.isPartOfSplitRoundAbout(candidate) && !candidate.isFirstLastNode(step.node)))) {
                    // a split roundabout is driven in whole ways: nothing is cut out of one
                    continue;
                }
                addGpxSteps(gpxGuide, queue, step, candidate, stops);
            }
        }
        return Collections.emptyList();
    }

    /** Roads the GPX path can use: those open to the mode of transport, including roundabouts. */
    static boolean isGpxRoad(Relation relation, Way way) {
        return way != null && way.isUsable() && way.getNodesCount() >= 2
            && PublicTransportMendRelationAction.isWaySuitableForMode(relation, way);
    }

    private static void addGpxSteps(
        GpxGuide gpxGuide,
        PriorityQueue<GpxStep> queue,
        GpxStep step,
        Way candidate,
        List<LatLon> stops
    ) {
        List<Node> nodes = candidate.getNodes();
        // a closed way is a ring: its last node is its first one, and it can be driven round
        boolean ring = candidate.isClosed();
        int size = ring ? nodes.size() - 1 : nodes.size();
        int direction = RouteUtils.isOnewayForPublicTransport(candidate);
        for (int i = 0; i < size; i++) {
            if (!nodes.get(i).equals(step.node)) {
                continue;
            }
            for (int offset : new int[] {1, -1}) {
                int j = i + offset;
                if (ring) {
                    j = (j + size) % size;
                } else if (j < 0 || j >= size) {
                    continue;
                }
                if ((offset > 0 && direction < 0) || (offset < 0 && direction > 0)) {
                    continue;
                }
                Node next = nodes.get(j);
                if (!next.isLatLonKnown() || !step.node.isLatLonKnown() || next.equals(step.from)) {
                    continue;
                }
                LatLon a = step.node.getCoor();
                LatLon b = next.getCoor();
                double deviation = gpxGuide.edgeDeviation(a, b);
                // going round a roundabout may well go back along the track for a moment
                if (deviation > GPX_CORRIDOR_METRES
                        || (!ring && gpxGuide.progressDelta(a, b) < -GPX_BACKWARD_METRES)) {
                    continue;
                }
                double ratio = deviation / GpxGuide.FOLLOW_THRESHOLD_METRES;
                int stage = step.stage;
                while (stage < stops.size() && distanceToSegment(stops.get(stage), a, b) <= GPX_STOP_REACH_METRES) {
                    stage++;
                }
                queue.add(new GpxStep(next, candidate, step.node,
                        step.cost + a.greatCircleDistance(b) * (1 + ratio * ratio), step, stage));
            }
        }
    }

    /** Turns the steps leading to {@code last} into one span per road driven. */
    private static List<Way> gpxSpans(GpxStep last, Map<Way, Way> previewSources) {
        LinkedList<GpxStep> steps = new LinkedList<>();
        for (GpxStep step = last; step != null && step.previous != null; step = step.previous) {
            steps.addFirst(step);
        }
        List<Way> spans = new ArrayList<>();
        int i = 0;
        while (i < steps.size()) {
            Way road = steps.get(i).way;
            Node begin = steps.get(i).from;
            int end = i;
            while (end + 1 < steps.size() && steps.get(end + 1).way == road) {
                end++;
            }
            Node finish = steps.get(end).node;
            if (road.isClosed()) {
                // a roundabout is added as a whole, like the relation holds it
                spans.add(road);
                i = end + 1;
                continue;
            }
            List<Node> nodes = road.getNodes();
            int a = nodes.indexOf(begin);
            int b = nodes.indexOf(finish);
            Way span = new Way();
            span.setNodes(nodes.subList(Math.min(a, b), Math.max(a, b) + 1));
            span.setKeys(road.getKeys());
            previewSources.put(span, road);
            spans.add(span);
            i = end + 1;
        }
        return spans;
    }
}
