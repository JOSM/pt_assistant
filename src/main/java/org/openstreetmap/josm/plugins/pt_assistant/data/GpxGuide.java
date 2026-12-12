// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;

/**
 * A GPX track that guides the routing helper: tells how closely a candidate way follows the track and
 * which areas have to be downloaded to cover everywhere the track goes.
 */
public final class GpxGuide {
    /** A candidate within this distance of the track counts as following it. */
    public static final double FOLLOW_THRESHOLD_METRES = GpxRouteComparison.DEFAULT_WAY_THRESHOLD_METRES;
    /** Only this much of a candidate (counted from where it is entered) is compared with the track. */
    static final double LOOKAHEAD_METRES = 150.0;
    private static final double SAMPLE_SPACING_METRES = 15.0;
    /** Longest stretch of track covered by a single download. */
    public static final double DEFAULT_PIECE_METRES = 1500.0;
    /** Margin around each piece, so that junctions next to the track are complete. */
    public static final double DEFAULT_PIECE_BUFFER_METRES = 150.0;
    private static final double MAX_RELATION_MEDIAN_METRES = GpxRouteComparison.DEFAULT_BBOX_BUFFER_METRES;
    private static final double METRES_PER_DEGREE_LAT = 111_320.0;

    private final TrackEntry track;

    public GpxGuide(TrackEntry track) {
        this.track = track;
    }

    public TrackEntry track() {
        return track;
    }

    /**
     * Finds the loaded track that belongs to the relation: the one its tags point to, the only one
     * loaded, or the one that its stops and ways are closest to.
     *
     * @return the guide, or {@code null} when no loaded track plausibly belongs to the relation
     */
    public static GpxGuide forRelation(Relation relation, List<TrackEntry> tracks) {
        if (relation == null || tracks == null || tracks.isEmpty()) {
            return null;
        }
        TrackEntry tagged = GpxRouteComparison.findTagMatchedTrack(relation, tracks);
        if (tagged != null) {
            return new GpxGuide(tagged);
        }
        List<LatLon> samples = memberCoordinates(relation);
        if (samples.isEmpty()) {
            return tracks.size() == 1 ? new GpxGuide(tracks.get(0)) : null;
        }
        TrackEntry best = null;
        double bestMedian = Double.POSITIVE_INFINITY;
        for (TrackEntry candidate : tracks) {
            double[] distances = samples.stream().mapToDouble(candidate::distanceMetres).toArray();
            Arrays.sort(distances);
            double median = distances[distances.length / 2];
            if (median < bestMedian) {
                bestMedian = median;
                best = candidate;
            }
        }
        return best != null && bestMedian <= MAX_RELATION_MEDIAN_METRES ? new GpxGuide(best) : null;
    }

    private static List<LatLon> memberCoordinates(Relation relation) {
        List<LatLon> result = new ArrayList<>();
        for (RelationMember member : relation.getMembers()) {
            OsmPrimitive primitive = member.getMember();
            if (primitive == null || primitive.isIncomplete()) {
                continue;
            }
            if (primitive instanceof Node node) {
                addIfKnown(result, node);
            } else if (primitive instanceof Way way) {
                way.getNodes().forEach(node -> addIfKnown(result, node));
            }
        }
        return result;
    }

    private static void addIfKnown(Collection<LatLon> target, Node node) {
        if (node.isLatLonKnown()) {
            target.add(node.getCoor());
        }
    }

    /**
     * How far, on average, the start of {@code way} lies from the track.
     *
     * @param way the candidate
     * @param entry the node the candidate is entered at; {@code null} measures from the way's first node
     * @return mean distance in metres over the first {@value #LOOKAHEAD_METRES} metres, or {@code NaN}
     *     when the way has no known geometry
     */
    public double deviation(Way way, Node entry) {
        if (way == null || way.getNodesCount() < 2) {
            return Double.NaN;
        }
        List<Node> nodes = way.getNodes();
        List<Integer> starts = new ArrayList<>();
        if (entry != null && way.containsNode(entry)) {
            for (int i = 0; i < nodes.size(); i++) {
                if (nodes.get(i).equals(entry)) {
                    starts.add(i);
                }
            }
        } else {
            starts.add(0);
        }
        double best = Double.NaN;
        for (int start : starts) {
            for (int step : new int[] {1, -1}) {
                double value = meanDistanceAlong(nodes, start, step);
                if (!Double.isNaN(value) && (Double.isNaN(best) || value < best)) {
                    best = value;
                }
            }
        }
        return best;
    }

    /** @return whether the start of {@code way} follows the track (see {@link #deviation}) */
    public boolean follows(Way way, Node entry) {
        double deviation = deviation(way, entry);
        return !Double.isNaN(deviation) && deviation <= FOLLOW_THRESHOLD_METRES;
    }

    private double meanDistanceAlong(List<Node> nodes, int start, int step) {
        int next = start + step;
        if (next < 0 || next >= nodes.size() || !nodes.get(start).isLatLonKnown()) {
            return Double.NaN;
        }
        double sum = 0;
        int count = 0;
        double walked = 0;
        LatLon from = nodes.get(start).getCoor();
        sum += track.distanceMetres(from);
        count++;
        for (int i = next; i >= 0 && i < nodes.size() && walked < LOOKAHEAD_METRES; i += step) {
            if (!nodes.get(i).isLatLonKnown()) {
                break;
            }
            LatLon to = nodes.get(i).getCoor();
            double length = from.greatCircleDistance(to);
            double usable = Math.min(length, LOOKAHEAD_METRES - walked);
            int pieces = Math.max(1, (int) Math.ceil(usable / SAMPLE_SPACING_METRES));
            for (int p = 1; p <= pieces; p++) {
                double fraction = length == 0 ? 0 : usable * p / pieces / length;
                sum += track.distanceMetres(interpolate(from, to, fraction));
                count++;
            }
            walked += length;
            from = to;
        }
        return sum / count;
    }

    /**
     * Cuts the whole track into pieces of at most {@code pieceMetres} each and returns their padded
     * bounds, skipping pieces that lie completely inside the area that has been downloaded already.
     *
     * @param covered the already downloaded area (in lon/lat), may be {@code null}
     */
    public List<Bounds> downloadPieces(Area covered, double pieceMetres, double bufferMetres) {
        List<Bounds> result = new ArrayList<>();
        for (Bounds piece : splitIntoPieces(track.points(), pieceMetres, bufferMetres)) {
            Rectangle2D rect = new Rectangle2D.Double(piece.getMinLon(), piece.getMinLat(),
                    piece.getMaxLon() - piece.getMinLon(), piece.getMaxLat() - piece.getMinLat());
            if (covered == null || !covered.contains(rect)) {
                result.add(piece);
            }
        }
        return result;
    }

    public List<Bounds> downloadPieces(Area covered) {
        return downloadPieces(covered, DEFAULT_PIECE_METRES, DEFAULT_PIECE_BUFFER_METRES);
    }

    static List<Bounds> splitIntoPieces(List<LatLon> points, double pieceMetres, double bufferMetres) {
        if (points == null || points.isEmpty()) {
            return Collections.emptyList();
        }
        List<Bounds> pieces = new ArrayList<>();
        double[] box = startBox(points.get(0));
        double length = 0;
        LatLon from = points.get(0);
        for (int i = 1; i < points.size(); i++) {
            LatLon to = points.get(i);
            double segment = from.greatCircleDistance(to);
            double consumed = 0;
            while (length + (segment - consumed) > pieceMetres && segment > 0) {
                double take = pieceMetres - length;
                consumed += take;
                LatLon cut = interpolate(from, to, consumed / segment);
                extend(box, cut);
                pieces.add(toBounds(box, bufferMetres));
                box = startBox(cut);
                length = 0;
            }
            length += segment - consumed;
            extend(box, to);
            from = to;
        }
        pieces.add(toBounds(box, bufferMetres));
        return pieces;
    }

    private static double[] startBox(LatLon point) {
        return new double[] {point.lat(), point.lon(), point.lat(), point.lon()};
    }

    private static void extend(double[] box, LatLon point) {
        box[0] = Math.min(box[0], point.lat());
        box[1] = Math.min(box[1], point.lon());
        box[2] = Math.max(box[2], point.lat());
        box[3] = Math.max(box[3], point.lon());
    }

    private static Bounds toBounds(double[] box, double bufferMetres) {
        double latPad = bufferMetres / METRES_PER_DEGREE_LAT;
        double midLat = (box[0] + box[2]) / 2;
        double lonPad = latPad / Math.max(0.01, Math.cos(Math.toRadians(midLat)));
        return new Bounds(box[0] - latPad, box[1] - lonPad, box[2] + latPad, box[3] + lonPad);
    }

    private static LatLon interpolate(LatLon a, LatLon b, double fraction) {
        return new LatLon(a.lat() + (b.lat() - a.lat()) * fraction, a.lon() + (b.lon() - a.lon()) * fraction);
    }
}
