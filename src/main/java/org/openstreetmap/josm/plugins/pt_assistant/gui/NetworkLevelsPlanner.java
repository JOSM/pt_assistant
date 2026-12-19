// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.network.BundleSegment;
import org.openstreetmap.josm.plugins.pt_assistant.network.DirectedWay;
import org.openstreetmap.josm.plugins.pt_assistant.network.Leg;
import org.openstreetmap.josm.plugins.pt_assistant.network.LineColors;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtStop;
import org.openstreetmap.josm.plugins.pt_assistant.network.StopVisit;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.plugins.pt_assistant.network.TripWay;

/**
 * The "network levels" view of a trip: its path cut into bundle segments (level 2), each in its own colour with a
 * tick where one ends; its legs (level 3) as a thin line beside the path, alternating in two shades; and its stops
 * (level 1), each once, with the numbers of the trip's visits to it. Where a way of the path is split at or near a
 * stop, the way arriving at the split and the way leaving it are shown in two colours.
 */
public final class NetworkLevelsPlanner {

    /** How far along the path from a stop a split between two ways still counts as at the stop. */
    public static final double NEAR_SPLIT_METRES = 30;

    /** The way that arrives at a split near a stop. */
    public static final Color ARRIVING = new Color(0xEF6C00);
    /** The way that leaves the split. */
    public static final Color LEAVING = new Color(0x00897B);

    static final Color LEG_DARK = new Color(0x37474F);
    static final Color LEG_LIGHT = new Color(0xB0BEC5);

    /** A run of the path on one bundle segment, nodes in the direction of travel. */
    public record SegmentPiece(BundleSegment segment, List<Node> nodes, Color colour) {
    }

    /** Where a bundle segment ends along the path: {@code at}, with {@code towards} the node before it. */
    public record SegmentEnd(Node at, Node towards) {
    }

    /** A leg's path, nodes in the direction of travel. */
    public record LegPiece(Leg leg, List<Node> nodes, Color colour) {
    }

    /**
     * A split of the path at or near a stop.
     *
     * @param split the node shared by the two ways
     * @param metres how far along the path the split is from the stop (0 when the stop is on it)
     */
    public record StopSplit(StopVisit visit, Way arriving, Way leaving, Node split, double metres) {
    }

    /** A stop, drawn once, with the 1-based numbers of the trip's visits to it. */
    public record StopMark(PtStop stop, OsmPrimitive primitive, boolean stopPosition, List<Integer> visits,
        boolean placed) {
    }

    public record Plan(List<SegmentPiece> segments, List<SegmentEnd> segmentEnds, List<LegPiece> legs,
        List<StopSplit> splits, List<StopMark> stops) {
    }

    private NetworkLevelsPlanner() {
    }

    public static Plan plan(Trip trip) {
        List<TripWay> ways = trip.ways();

        // level 2: runs of the path on one segment; a new run where the segment changes or at a gap
        List<SegmentPiece> segments = new ArrayList<>();
        List<SegmentEnd> ends = new ArrayList<>();
        Map<BundleSegment, Color> colours = new LinkedHashMap<>();
        Set<Color> used = new HashSet<>();
        List<Node> run = new ArrayList<>();
        BundleSegment current = null;
        for (int k = 0; k < ways.size(); k++) {
            TripWay tw = ways.get(k);
            boolean newRun = current == null || tw.segment() != current || !tw.linkedToPrevious();
            if (newRun && current != null) {
                segments.add(new SegmentPiece(current, List.copyOf(run), colours.get(current)));
                if (tw.linkedToPrevious() && run.size() >= 2) {
                    ends.add(new SegmentEnd(run.get(run.size() - 1), run.get(run.size() - 2)));
                }
                run = new ArrayList<>();
            }
            current = tw.segment();
            colours.computeIfAbsent(current, s -> {
                Color c = LineColors.distinctFallback(colours.size(), used);
                used.add(c);
                return c;
            });
            append(run, nodes(tw.way()));
        }
        if (current != null) {
            segments.add(new SegmentPiece(current, List.copyOf(run), colours.get(current)));
        }

        // level 3: the legs, alternating shades so that their ends show
        List<LegPiece> legs = new ArrayList<>();
        int n = 0;
        for (Leg leg : trip.legs()) {
            List<Node> nodes = legNodes(trip, leg);
            if (nodes.size() >= 2) {
                legs.add(new LegPiece(leg, nodes, n % 2 == 0 ? LEG_DARK : LEG_LIGHT));
            }
            n++;
        }

        // splits at or near the stops
        List<StopSplit> splits = new ArrayList<>();
        for (StopVisit v : trip.visits()) {
            StopSplit s = splitNear(ways, v);
            if (s != null) {
                splits.add(s);
            }
        }

        // level 1: each stop once
        Map<PtStop, List<Integer>> numbers = new LinkedHashMap<>();
        Map<PtStop, Boolean> placed = new LinkedHashMap<>();
        List<StopVisit> visits = trip.visits();
        for (int i = 0; i < visits.size(); i++) {
            StopVisit v = visits.get(i);
            numbers.computeIfAbsent(v.stop(), x -> new ArrayList<>()).add(i + 1);
            placed.merge(v.stop(), v.placed(), Boolean::logicalOr);
        }
        List<StopMark> stops = new ArrayList<>();
        for (Map.Entry<PtStop, List<Integer>> e : numbers.entrySet()) {
            PtStop s = e.getKey();
            OsmPrimitive p = s.primitive();
            if (p != null) {
                stops.add(new StopMark(s, p, s.platform() == null, List.copyOf(e.getValue()), placed.get(s)));
            }
        }
        return new Plan(segments, ends, legs, splits, stops);
    }

    /**
     * Returns the split between two joined ways of the path nearest the visit's node, if it is at most
     * {@link #NEAR_SPLIT_METRES} along the path from it.
     */
    static StopSplit splitNear(List<TripWay> ways, StopVisit v) {
        if (!v.placed() || v.node() == null || v.wayIndex() < 0 || v.wayIndex() >= ways.size()) {
            return null;
        }
        int k = v.wayIndex();
        List<Node> nodes = nodes(ways.get(k).way());
        int at = nodes.indexOf(v.node());
        if (at < 0) {
            return null;
        }
        StopSplit best = null;
        if (k + 1 < ways.size() && ways.get(k + 1).linkedToPrevious()) {
            double d = along(nodes, at, nodes.size() - 1);
            if (d <= NEAR_SPLIT_METRES) {
                best = new StopSplit(v, ways.get(k).way().way(), ways.get(k + 1).way().way(),
                    nodes.get(nodes.size() - 1), d);
            }
        }
        if (k > 0 && ways.get(k).linkedToPrevious()) {
            double d = along(nodes, 0, at);
            if (d <= NEAR_SPLIT_METRES && (best == null || d < best.metres())) {
                best = new StopSplit(v, ways.get(k - 1).way().way(), ways.get(k).way().way(), nodes.get(0), d);
            }
        }
        return best;
    }

    private static double along(List<Node> nodes, int from, int to) {
        double d = 0;
        for (int i = from; i < to; i++) {
            Node a = nodes.get(i);
            Node b = nodes.get(i + 1);
            if (!a.isLatLonKnown() || !b.isLatLonKnown()) {
                return Double.MAX_VALUE;
            }
            d += a.getCoor().greatCircleDistance(b.getCoor());
        }
        return d;
    }

    /** The leg's nodes, from its stop to the next, cut inside the first and last way where a stop lies inside. */
    private static List<Node> legNodes(Trip trip, Leg leg) {
        List<Node> out = new ArrayList<>();
        if (leg.fromWay() < 0 || leg.toWay() < leg.fromWay()) {
            return out;
        }
        for (int k = leg.fromWay(); k <= leg.toWay() && k < trip.ways().size(); k++) {
            List<Node> nodes = nodes(trip.ways().get(k).way());
            int from = 0;
            int to = nodes.size() - 1;
            if (k == leg.fromWay() && leg.from().node() != null && nodes.contains(leg.from().node())) {
                from = nodes.indexOf(leg.from().node());
            }
            if (k == leg.toWay() && leg.to().node() != null && nodes.contains(leg.to().node())) {
                to = nodes.lastIndexOf(leg.to().node());
            }
            if (from <= to) {
                append(out, nodes.subList(from, to + 1));
            }
        }
        return out;
    }

    private static List<Node> nodes(DirectedWay w) {
        return w.known() ? w.nodes() : w.way().getNodes();
    }

    private static void append(List<Node> run, List<Node> nodes) {
        for (Node node : nodes) {
            if (run.isEmpty() || run.get(run.size() - 1) != node) {
                run.add(node);
            }
        }
    }
}
