// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.plugins.pt_assistant.gui.RainbowRouteSegmenter.StopColor;
import org.openstreetmap.josm.plugins.pt_assistant.network.BundleSegment;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtStop;
import org.openstreetmap.josm.plugins.pt_assistant.network.StopVisit;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.plugins.pt_assistant.network.TripWay;

/**
 * Rainbow colouring of a trip from the network model: stops coloured by their order, and the path between them
 * cut at the stops themselves (also where a stop lies inside a way), with gaps and stops off the path marked.
 */
public final class RainbowLegPlanner {

    /** A part of the path, as nodes in the direction of travel. */
    public record Piece(List<Node> nodes, Color colour) {
    }

    /** Where the path is broken: the trip leaves {@code end} and continues at {@code start}. */
    public record GapMark(Node end, Node start) {
    }

    public record RainbowLegPlan(List<StopColor> stops, List<Piece> pieces, List<GapMark> gaps,
        List<OsmPrimitive> unplaced) {
    }

    static final Color UNATTACHED_COLOR = new Color(160, 160, 160, 200);

    private record RawPiece(List<Node> nodes, int leg, BundleSegment segment) {
    }

    private RainbowLegPlanner() {
    }

    public static RainbowLegPlan plan(Trip trip, RainbowSegmentStyle style) {
        RainbowSegmentStyle resolved = style == null ? RainbowSegmentStyle.OPPOSITE_TO_STOPS : style;

        List<StopVisit> visits = trip.visits();
        List<StopVisit> placed = visits.stream().filter(StopVisit::placed).toList();
        List<StopColor> stops = new ArrayList<>();
        List<OsmPrimitive> unplaced = new ArrayList<>();
        Color[] placedColours = new Color[placed.size()];
        for (int i = 0; i < placed.size(); i++) {
            placedColours[i] = RainbowRouteSegmenter.stopColor(i, placed.size());
            addStop(stops, placed.get(i).stop(), i, placedColours[i]);
        }
        for (StopVisit v : visits) {
            if (!v.placed()) {
                PtStop s = v.stop();
                if (s.platform() != null) {
                    unplaced.add(s.platform());
                }
                if (s.stopPosition() != null && s.stopPosition() != s.platform()) {
                    unplaced.add(s.stopPosition());
                }
            }
        }

        // cut points: per trip way, node index -> placed visit index
        Map<Integer, TreeMap<Integer, Integer>> cuts = new HashMap<>();
        for (int i = 0; i < placed.size(); i++) {
            StopVisit v = placed.get(i);
            List<Node> nodes = nodesOf(trip.ways().get(v.wayIndex()));
            int at = v.node() == null ? -1 : nodes.indexOf(v.node());
            if (at < 0) {
                // the stop is placed on the way without a node on it: cut at the way's start
                at = 0;
            }
            cuts.computeIfAbsent(v.wayIndex(), k -> new TreeMap<>()).put(at, i);
        }

        List<RawPiece> raw = new ArrayList<>();
        List<GapMark> gaps = new ArrayList<>();
        int leg = -1;
        Node previousExit = null;
        for (int w = 0; w < trip.ways().size(); w++) {
            TripWay tw = trip.ways().get(w);
            List<Node> nodes = nodesOf(tw);
            if (w > 0 && !tw.linkedToPrevious() && previousExit != null && !nodes.isEmpty()) {
                gaps.add(new GapMark(previousExit, nodes.get(0)));
            }
            int from = 0;
            for (Map.Entry<Integer, Integer> cut : cuts.getOrDefault(w, new TreeMap<>()).entrySet()) {
                int at = cut.getKey();
                if (at > from) {
                    raw.add(new RawPiece(nodes.subList(from, at + 1), leg, tw.segment()));
                }
                from = Math.max(from, at);
                leg = cut.getValue();
            }
            if (nodes.size() - 1 > from) {
                raw.add(new RawPiece(nodes.subList(from, nodes.size()), leg, tw.segment()));
            }
            if (!nodes.isEmpty()) {
                previousExit = nodes.get(nodes.size() - 1);
            }
        }

        int lastLeg = placed.size() - 2;
        List<Piece> pieces = new ArrayList<>(raw.size());
        if (resolved == RainbowSegmentStyle.ALTERNATING) {
            boolean bySegment = raw.stream().map(RawPiece::segment).distinct().count() > 1;
            int index = 0;
            for (int i = 0; i < raw.size(); i++) {
                RawPiece p = raw.get(i);
                if (i > 0) {
                    RawPiece q = raw.get(i - 1);
                    if (bySegment ? p.segment() != q.segment() : p.leg() != q.leg()) {
                        index++;
                    }
                }
                Color c = !bySegment && (p.leg() < 0 || p.leg() > lastLeg)
                    ? UNATTACHED_COLOR : RainbowRouteSegmenter.alternatingSegmentColor(index);
                pieces.add(new Piece(List.copyOf(p.nodes()), c));
            }
        } else {
            Map<Integer, Integer> counts = new HashMap<>();
            raw.forEach(p -> counts.merge(p.leg(), 1, Integer::sum));
            Map<Integer, Integer> seen = new HashMap<>();
            for (RawPiece p : raw) {
                Color c;
                if (p.leg() < 0 || p.leg() > lastLeg) {
                    c = UNATTACHED_COLOR;
                } else {
                    int count = counts.get(p.leg());
                    int pos = seen.merge(p.leg(), 1, Integer::sum) - 1;
                    double t = count <= 1 ? 0.5 : (pos + 0.5) / count;
                    c = RainbowRouteSegmenter.oppositeContrastColor(RainbowRouteSegmenter.interpolateColor(
                        placedColours[p.leg()], placedColours[p.leg() + 1], t));
                }
                pieces.add(new Piece(List.copyOf(p.nodes()), c));
            }
        }
        return new RainbowLegPlan(List.copyOf(stops), List.copyOf(pieces), List.copyOf(gaps), List.copyOf(unplaced));
    }

    private static void addStop(List<StopColor> stops, PtStop stop, int index, Color colour) {
        if (stop.stopPosition() != null) {
            stops.add(new StopColor(stop.stopPosition(), true, index, colour));
        }
        if (stop.platform() != null && stop.platform() != stop.stopPosition()) {
            stops.add(new StopColor(stop.platform(), false, index, colour));
        }
    }

    private static List<Node> nodesOf(TripWay tw) {
        return tw.way().known() ? tw.way().nodes() : tw.way().way().getNodes();
    }
}
