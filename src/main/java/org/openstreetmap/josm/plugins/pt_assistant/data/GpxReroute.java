// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.ComparisonResult;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.plugins.pt_assistant.network.TripWay;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;

/**
 * Puts a route back on its GPX track where it was mapped along other roads: each stretch of the route that leaves
 * the track (consecutive diverging ways, at least one of them mostly off the track) is replaced by the cheapest path
 * over the loaded roads between the nodes where the route leaves and rejoins the track. A road costs more the
 * further it lies from the track, so the path follows the track wherever the roads allow it.
 */
public final class GpxReroute {

    /** A path that strays further than this from the track does not follow it: the roads are probably not loaded. */
    public static final double MAX_PATH_DEVIATION_METRES = 30;
    /** Roads further than this from the stretch of track are not considered. */
    static final double CORRIDOR_METRES = 150;
    /** Distance from the track at which a road costs twice its length. */
    static final double DEVIATION_SCALE_METRES = 10;
    /** The stretch of track a section is matched with reaches this far past the nodes where it leaves and rejoins. */
    static final double TRACK_MARGIN_METRES = 300;
    /** A way whose exit lies this much further back along the track than its entry is travelled against it. */
    static final double BACKWARDS_METRES = 20;
    /** Ways that seem to follow the track between two stretches off it, shorter than this, belong to the stretch. */
    static final double SHORT_FOLLOW_METRES = 150;
    /** At the start or end of a route the new path starts or ends at a road node this close to the track's end. */
    static final double TRACK_END_METRES = 30;

    /**
     * A part of a way on the new path, in the direction of travel.
     *
     * @param way the way the path follows for this step
     * @param fromIndex index of the node where the path enters the way
     * @param toIndex index of the node where it leaves it
     * @param forward whether the path runs in the way's direction (needed for a closed way passed its first node)
     */
    public record Step(Way way, int fromIndex, int toIndex, boolean forward) {
        public Step(Way way, int fromIndex, int toIndex) {
            this(way, fromIndex, toIndex, toIndex >= fromIndex);
        }

        public Node from() {
            return way.getNode(fromIndex);
        }

        public Node to() {
            return way.getNode(toIndex);
        }

        /** Returns the nodes of the step in the direction of travel (around a closed way past its first node too). */
        public List<Node> nodes() {
            List<Node> out = new ArrayList<>();
            int n = way.getNodesCount();
            int dir = forward ? 1 : -1;
            int i = fromIndex;
            Node end = way.getNode(toIndex);
            out.add(way.getNode(i));
            for (int guard = 0; way.getNode(i) != end && guard < n; guard++) {
                i += dir;
                if (way.isClosed()) {
                    // index 0 and n-1 are the same node
                    i = Math.floorMod(i, n - 1);
                } else if (i < 0 || i >= n) {
                    break;
                }
                out.add(way.getNode(i));
            }
            return out;
        }

        /** Returns the nodes to split the way at, so that one piece is exactly this step; none for closed ways. */
        public List<Node> splitNodes() {
            if (way.isClosed()) {
                return List.of();
            }
            int lo = Math.min(fromIndex, toIndex);
            int hi = Math.max(fromIndex, toIndex);
            List<Node> out = new ArrayList<>(2);
            if (lo > 0) {
                out.add(way.getNode(lo));
            }
            if (hi < way.getNodesCount() - 1) {
                out.add(way.getNode(hi));
            }
            return out;
        }
    }

    /**
     * A stretch of the route that leaves the track.
     *
     * @param remove the route's ways in the stretch
     * @param start the node where the route leaves the track (the end of the last way that follows it)
     * @param end the node where it rejoins the track
     * @param track the part of the track that the new path should follow
     */
    public record Section(List<Way> remove, Node start, Node end, TrackEntry track) {
    }

    private GpxReroute() {
        // static only
    }

    /**
     * Finds the stretches of the route that leave its track.
     *
     * @param trip the route's trip, built from its current members
     * @param result the route compared with its track
     * @return the stretches of the route that leave the track, between ways that follow it
     */
    public static List<Section> sections(DataSet ds, Relation route, Trip trip, ComparisonResult result) {
        TrackEntry track = result.track();
        Set<Way> diverging = new HashSet<>(result.divergingWays());
        Set<Way> offTrack = new HashSet<>(result.offTrackWays());
        List<TripWay> ways = trip.ways();
        int n = ways.size();
        // per way: 0 follows the track, 1 diverges a little, 2 is off the track or travelled against it
        int[] state = new int[n];
        for (int k = 0; k < n; k++) {
            TripWay tw = ways.get(k);
            Way w = tw.way().way();
            state[k] = offTrack.contains(w) || backwards(tw, track) ? 2 : diverging.contains(w) ? 1 : 0;
        }
        // a short stretch that only seems to follow the track between two stretches off it (a bridge crossing it)
        for (int k = 0; k < n;) {
            if (state[k] != 0) {
                k++;
                continue;
            }
            int e = k;
            double length = 0;
            while (e < n && state[e] == 0) {
                length += ways.get(e).way().way().getLength();
                e++;
            }
            if (k > 0 && e < n && length < SHORT_FOLLOW_METRES && runHasOff(state, k - 1, -1) && runHasOff(state, e, 1)) {
                for (int x = k; x < e; x++) {
                    state[x] = 1;
                }
            }
            k = e;
        }
        List<Section> sections = new ArrayList<>();
        for (int i = 0; i < n;) {
            if (state[i] == 0) {
                i++;
                continue;
            }
            int j = i;
            boolean anyOff = false;
            while (j < n && state[j] != 0) {
                anyOff |= state[j] == 2;
                j++;
            }
            if (anyOff) {
                // ways i .. j-1 leave the track: from the last way that follows it to the next, or to the track's ends
                Node start = i > 0 ? ways.get(i - 1).way().exit() : nearestRoadNode(ds, route, track.points().get(0));
                Node end = j < n ? ways.get(j).way().entry()
                    : nearestRoadNode(ds, route, track.points().get(track.points().size() - 1));
                if (start != null && end != null && start.isLatLonKnown() && end.isLatLonKnown()) {
                    Set<Way> remove = new LinkedHashSet<>();
                    for (int k = i; k < j; k++) {
                        remove.add(ways.get(k).way().way());
                    }
                    sections.add(new Section(List.copyOf(remove), start, end,
                        trackPart(track, start.getCoor(), end.getCoor())));
                }
            }
            i = j;
        }
        return sections;
    }

    /** Returns whether the run of non-following ways from {@code k} in direction {@code step} has a way off the track. */
    private static boolean runHasOff(int[] state, int k, int step) {
        for (int x = k; x >= 0 && x < state.length && state[x] != 0; x += step) {
            if (state[x] == 2) {
                return true;
            }
        }
        return false;
    }

    /** Returns whether the route takes the way against the direction of the track. */
    static boolean backwards(TripWay tw, TrackEntry track) {
        Node entry = tw.way().entry();
        Node exit = tw.way().exit();
        if (entry == null || exit == null || !entry.isLatLonKnown() || !exit.isLatLonKnown()
            || tw.way().way().getLength() < BACKWARDS_METRES) {
            return false;
        }
        return track.progressMetres(exit.getCoor()) < track.progressMetres(entry.getCoor()) - BACKWARDS_METRES;
    }

    /** Returns the node of a road the route may use nearest to {@code point}, within {@link #TRACK_END_METRES}. */
    static Node nearestRoadNode(DataSet ds, Relation route, LatLon point) {
        double d = TRACK_END_METRES / 111_320.0;
        double dLon = d / Math.max(0.1, Math.cos(Math.toRadians(point.lat())));
        Node best = null;
        double bestDistance = TRACK_END_METRES;
        for (Way w : ds.searchWays(new BBox(point.lon() - dLon, point.lat() - d, point.lon() + dLon, point.lat() + d))) {
            if (w.isDeleted() || w.isIncomplete() || !StopWayFinder.isWaySuitableForMode(route, w)) {
                continue;
            }
            for (Node node : w.getNodes()) {
                if (node.isLatLonKnown() && node.getCoor().greatCircleDistance(point) < bestDistance) {
                    best = node;
                    bestDistance = node.getCoor().greatCircleDistance(point);
                }
            }
        }
        return best;
    }

    /** Returns the part of the track between the points nearest to {@code from} and {@code to}, with a margin. */
    static TrackEntry trackPart(TrackEntry track, LatLon from, LatLon to) {
        double a = track.progressMetres(from);
        double b = track.progressMetres(to);
        double lo = Math.min(a, b) - TRACK_MARGIN_METRES;
        double hi = Math.max(a, b) + TRACK_MARGIN_METRES;
        List<LatLon> points = track.points();
        List<LatLon> part = new ArrayList<>();
        double walked = 0;
        for (int i = 0; i < points.size(); i++) {
            if (i > 0) {
                walked += points.get(i - 1).greatCircleDistance(points.get(i));
            }
            if (walked >= lo && walked <= hi) {
                part.add(points.get(i));
            }
        }
        if (part.size() < 2) {
            part = List.of(from, to);
        }
        return new TrackEntry(track.name(), part);
    }

    private record Edge(Node to, Way way, int fromIndex, int toIndex, double cost) {
    }

    /**
     * Finds the cheapest path along the section's track over the loaded roads.
     *
     * @param ds the loaded data
     * @param route the route, for the ways its mode may use and its oneway rules
     * @return the cheapest path from the section's start to its end along the section's track, or null if the
     * loaded roads do not connect them
     */
    public static List<Step> path(DataSet ds, Relation route, Section section) {
        TrackEntry track = section.track();
        Map<Node, List<Edge>> graph = graph(ds, route, track);
        Map<Node, Double> cost = new HashMap<>();
        Map<Node, Edge> via = new HashMap<>();
        Map<Node, Node> previous = new HashMap<>();
        record Entry(Node node, double cost) {
        }
        PriorityQueue<Entry> queue = new PriorityQueue<>((x, y) -> Double.compare(x.cost(), y.cost()));
        cost.put(section.start(), 0.0);
        queue.add(new Entry(section.start(), 0));
        while (!queue.isEmpty()) {
            Entry e = queue.poll();
            if (e.cost() > cost.getOrDefault(e.node(), Double.MAX_VALUE)) {
                continue;
            }
            if (e.node() == section.end()) {
                break;
            }
            for (Edge edge : graph.getOrDefault(e.node(), List.of())) {
                double c = e.cost() + edge.cost();
                if (c < cost.getOrDefault(edge.to(), Double.MAX_VALUE)) {
                    cost.put(edge.to(), c);
                    via.put(edge.to(), edge);
                    previous.put(edge.to(), e.node());
                    queue.add(new Entry(edge.to(), c));
                }
            }
        }
        if (!via.containsKey(section.end())) {
            return section.start() == section.end() ? List.of() : null;
        }
        List<Edge> edges = new ArrayList<>();
        for (Node n = section.end(); n != section.start(); n = previous.get(n)) {
            edges.add(0, via.get(n));
        }
        return steps(edges);
    }

    /** Joins consecutive edges along one way into steps. */
    private static List<Step> steps(List<Edge> edges) {
        List<Step> steps = new ArrayList<>();
        for (Edge e : edges) {
            boolean forward = e.toIndex() > e.fromIndex();
            Step last = steps.isEmpty() ? null : steps.get(steps.size() - 1);
            // the same way on in the same direction; on a closed way also past its first node
            if (last != null && last.way() == e.way() && last.forward() == forward
                    && last.to() == e.way().getNode(e.fromIndex())) {
                steps.set(steps.size() - 1, new Step(e.way(), last.fromIndex(), e.toIndex(), forward));
            } else {
                steps.add(new Step(e.way(), e.fromIndex(), e.toIndex(), forward));
            }
        }
        return steps;
    }

    /** The roads the route's mode may use near the stretch of track, as directed edges priced by their deviation. */
    private static Map<Node, List<Edge>> graph(DataSet ds, Relation route, TrackEntry track) {
        BBox box = new BBox(track.bbox());
        double pad = CORRIDOR_METRES / 111_320.0;
        double padLon = pad / Math.max(0.1, Math.cos(Math.toRadians(box.getCenter().lat())));
        BBox search = new BBox(box.getTopLeftLon() - padLon, box.getBottomRightLat() - pad,
            box.getBottomRightLon() + padLon, box.getTopLeftLat() + pad);
        Map<Node, List<Edge>> graph = new HashMap<>();
        for (Way w : ds.searchWays(search)) {
            if (w.isDeleted() || w.isIncomplete() || w.getNodesCount() < 2
                || !StopWayFinder.isWaySuitableForMode(route, w) || closedToRoute(w)) {
                continue;
            }
            int oneway = RouteUtils.isOnewayForPublicTransport(w, route);
            for (int i = 0; i + 1 < w.getNodesCount(); i++) {
                Node a = w.getNode(i);
                Node b = w.getNode(i + 1);
                if (!a.isLatLonKnown() || !b.isLatLonKnown()) {
                    continue;
                }
                double deviation = deviation(track, a.getCoor(), b.getCoor());
                if (deviation > CORRIDOR_METRES) {
                    continue;
                }
                double length = a.getCoor().greatCircleDistance(b.getCoor());
                double c = length * (1 + Math.pow(deviation / DEVIATION_SCALE_METRES, 2)) + 0.01;
                if (oneway != -1) {
                    graph.computeIfAbsent(a, k -> new ArrayList<>()).add(new Edge(b, w, i, i + 1, c));
                }
                if (oneway != 1) {
                    graph.computeIfAbsent(b, k -> new ArrayList<>()).add(new Edge(a, w, i + 1, i, c));
                }
            }
        }
        return graph;
    }

    /** Returns whether the way is closed to traffic (access=no or private) without an exception for buses or motor vehicles. */
    static boolean closedToRoute(Way w) {
        return w.hasTag("access", "no", "private") && !w.hasTag("bus", "yes", "designated", "permissive")
            && !w.hasTag("psv", "yes", "designated", "permissive") && !WayUtils.isOpenToBusesAsMotorVehicles(w);
    }

    /** Returns the largest distance from the track of points along the segment. */
    private static double deviation(TrackEntry track, LatLon a, LatLon b) {
        double length = a.greatCircleDistance(b);
        int steps = Math.max(2, (int) Math.ceil(length / 10));
        double max = 0;
        for (int k = 1; k < steps; k++) {
            double f = (double) k / steps;
            max = Math.max(max, track.distanceMetres(
                new LatLon(a.lat() + (b.lat() - a.lat()) * f, a.lon() + (b.lon() - a.lon()) * f)));
        }
        return max;
    }

    /** Returns the largest distance between the path and its section's track, in metres. */
    public static double maxDeviation(List<Step> path, TrackEntry track) {
        double max = 0;
        for (Step s : path) {
            List<Node> nodes = s.nodes();
            for (int i = 0; i + 1 < nodes.size(); i++) {
                max = Math.max(max, deviation(track, nodes.get(i).getCoor(), nodes.get(i + 1).getCoor()));
                max = Math.max(max, track.distanceMetres(nodes.get(i + 1).getCoor()));
            }
        }
        return max;
    }

    /**
     * Replaces the given ways of the members with the ways of a path.
     *
     * @param remove the ways to take out (all their non-stop members)
     * @param path the ways to put in, in order, where the first of the removed ones was
     * @return the new members
     */
    public static List<RelationMember> replace(List<RelationMember> members, Collection<Way> remove, List<Way> path) {
        Set<Way> gone = new HashSet<>(remove);
        List<RelationMember> out = new ArrayList<>(members.size() + path.size());
        boolean inserted = false;
        for (RelationMember m : members) {
            boolean stopRole = m.getRole().startsWith("platform") || m.getRole().startsWith("stop");
            if (m.isWay() && gone.contains(m.getWay()) && !stopRole) {
                if (!inserted) {
                    path.forEach(w -> out.add(new RelationMember("", w)));
                    inserted = true;
                }
                continue;
            }
            out.add(m);
        }
        if (!inserted) {
            path.forEach(w -> out.add(new RelationMember("", w)));
        }
        return out;
    }
}
