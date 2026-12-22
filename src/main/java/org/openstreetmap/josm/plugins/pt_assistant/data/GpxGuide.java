// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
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
     * loaded, or the one that agrees best with the relation's ways and stops. Several variants of one line
     * usually run along the same roads, so the choice weighs the share of the relation's ways that lie on
     * the track, the share of the track that the relation covers, and the share of its stops that the
     * track passes.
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
        List<LatLon> waySamples = new ArrayList<>();
        List<LatLon> stops = new ArrayList<>();
        collectMemberSamples(relation, waySamples, stops);
        if (waySamples.isEmpty() && stops.isEmpty()) {
            return tracks.size() == 1 ? new GpxGuide(tracks.get(0)) : null;
        }
        TrackEntry best = null;
        double bestScore = 0;
        for (TrackEntry candidate : tracks) {
            double onTrack = shareWithin(waySamples, candidate, FOLLOW_THRESHOLD_METRES);
            double stopsPassed = shareWithin(stops, candidate, GpxRouteComparison.DEFAULT_STOP_THRESHOLD_METRES);
            if ((!waySamples.isEmpty() && onTrack < MIN_WAY_SHARE)
                    || (waySamples.isEmpty() && stopsPassed < MIN_STOP_SHARE)) {
                continue;
            }
            double covered = waySamples.isEmpty() ? 1 : shareCovered(candidate, waySamples);
            // a partly mapped relation covers little of any track, so that share only breaks ties
            double score = onTrack * stopsPassed * (0.5 + 0.5 * covered);
            if (score > bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        return best == null ? null : new GpxGuide(best);
    }

    private static final double MIN_WAY_SHARE = 0.3;
    private static final double MIN_STOP_SHARE = 0.5;
    private static final double MEMBER_SAMPLE_SPACING_METRES = 20.0;
    private static final int MAX_MEMBER_SAMPLES = 3000;

    private static void collectMemberSamples(Relation relation, List<LatLon> waySamples, List<LatLon> stops) {
        for (RelationMember member : relation.getMembers()) {
            OsmPrimitive primitive = member.getMember();
            if (primitive == null || primitive.isIncomplete()) {
                continue;
            }
            boolean stopRole = member.getRole().startsWith("stop") || member.getRole().startsWith("platform");
            if (primitive instanceof Node node) {
                if (stopRole && node.isLatLonKnown()) {
                    stops.add(node.getCoor());
                }
            } else if (primitive instanceof Way way) {
                List<LatLon> coordinates = new ArrayList<>();
                way.getNodes().stream().filter(Node::isLatLonKnown).forEach(node -> coordinates.add(node.getCoor()));
                if (stopRole) {
                    if (!coordinates.isEmpty()) {
                        stops.add(coordinates.get(0));
                    }
                } else {
                    waySamples.addAll(sampleAlong(coordinates, MEMBER_SAMPLE_SPACING_METRES));
                }
            }
        }
        if (waySamples.size() > MAX_MEMBER_SAMPLES) {
            int every = (waySamples.size() + MAX_MEMBER_SAMPLES - 1) / MAX_MEMBER_SAMPLES;
            List<LatLon> thinned = new ArrayList<>();
            for (int i = 0; i < waySamples.size(); i += every) {
                thinned.add(waySamples.get(i));
            }
            waySamples.clear();
            waySamples.addAll(thinned);
        }
    }

    private static double shareWithin(List<LatLon> points, TrackEntry track, double metres) {
        if (points.isEmpty()) {
            return 1;
        }
        long near = points.stream().filter(point -> track.distanceMetres(point) <= metres).count();
        return (double) near / points.size();
    }

    /** Returns the share of the track (sampled) that lies within a way length of the relation's samples. */
    private static double shareCovered(TrackEntry track, List<LatLon> waySamples) {
        List<LatLon> trackSamples = sampleAlong(track.points(), MEMBER_SAMPLE_SPACING_METRES * 2);
        if (trackSamples.isEmpty()) {
            return 0;
        }
        double tolerance = FOLLOW_THRESHOLD_METRES + MEMBER_SAMPLE_SPACING_METRES;
        long covered = trackSamples.stream().filter(point -> {
            double lonScale = Math.cos(Math.toRadians(point.lat())) * METRES_PER_DEGREE_LAT;
            for (LatLon sample : waySamples) {
                double dx = (sample.lon() - point.lon()) * lonScale;
                double dy = (sample.lat() - point.lat()) * METRES_PER_DEGREE_LAT;
                if (dx * dx + dy * dy <= tolerance * tolerance) {
                    return true;
                }
            }
            return false;
        }).count();
        return (double) covered / trackSamples.size();
    }

    /** Returns the points of {@code coordinates} plus extra ones, so that none are further apart than {@code spacing}. */
    static List<LatLon> sampleAlong(List<LatLon> coordinates, double spacing) {
        List<LatLon> samples = new ArrayList<>();
        for (int i = 0; i < coordinates.size(); i++) {
            LatLon to = coordinates.get(i);
            if (i > 0) {
                LatLon from = coordinates.get(i - 1);
                int pieces = (int) Math.ceil(from.greatCircleDistance(to) / spacing);
                for (int p = 1; p < pieces; p++) {
                    samples.add(interpolate(from, to, (double) p / pieces));
                }
            }
            samples.add(to);
        }
        return samples;
    }

    /**
     * The result of walking along a way: how far it is from the track, and which way it goes along it.
     *
     * @param mean the mean distance in metres of the points walked from the track
     * @param progress how many metres the walk moved along the track, negative if it went against it
     * @param walked how many metres were walked along the way, at most the lookahead
     */
    private record Walk(double mean, double progress, double walked) {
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
        Walk walk = bestWalk(way, entry);
        return walk == null ? Double.NaN : walk.mean();
    }

    /** Returns whether the start of {@code way} follows the track (see {@link #deviation}). */
    public boolean follows(Way way, Node entry) {
        double deviation = deviation(way, entry);
        return !Double.isNaN(deviation) && deviation <= FOLLOW_THRESHOLD_METRES;
    }

    /**
     * Whether a vehicle entering {@code way} at {@code entry} travels in the direction of the track.
     *
     * @return {@code 1} when it goes along the track, {@code -1} when it goes against it, and {@code 0} when
     *     that is unknown: the way is not on the track, or too short to tell
     */
    public int travelDirection(Way way, Node entry) {
        Walk walk = bestWalk(way, entry);
        if (walk == null || walk.mean() > FOLLOW_THRESHOLD_METRES || walk.walked() < MIN_DIRECTION_METRES
                || Math.abs(walk.progress()) < MIN_DIRECTION_METRES) {
            return 0;
        }
        return walk.progress() > 0 ? 1 : -1;
    }

    /**
     * Returns the share (0 to 1) of the points along all of {@code path} that are within.
     *     {@value #FOLLOW_THRESHOLD_METRES} metres of the track; {@code NaN} for an empty path
     */
    public double followShare(List<Way> path) {
        List<LatLon> points = new ArrayList<>();
        for (Way way : path) {
            List<LatLon> coordinates = new ArrayList<>();
            way.getNodes().stream().filter(Node::isLatLonKnown).forEach(node -> coordinates.add(node.getCoor()));
            points.addAll(sampleAlong(coordinates, SAMPLE_SPACING_METRES));
        }
        if (points.isEmpty()) {
            return Double.NaN;
        }
        long near = points.stream().filter(point -> track.distanceMetres(point) <= FOLLOW_THRESHOLD_METRES).count();
        return (double) near / points.size();
    }

    /**
     * Returns the share (0 to 1) of the track that the {@code ways} lie on: how much of the track a route with.
     *     these ways covers already; {@code NaN} when the track has no points
     */
    public double coverage(List<Way> ways) {
        if (track.points().isEmpty()) {
            return Double.NaN;
        }
        List<LatLon> samples = new ArrayList<>();
        for (Way way : ways) {
            List<LatLon> coordinates = new ArrayList<>();
            way.getNodes().stream().filter(Node::isLatLonKnown).forEach(node -> coordinates.add(node.getCoor()));
            for (LatLon point : sampleAlong(coordinates, MEMBER_SAMPLE_SPACING_METRES)) {
                // only where the way is on the track: a way that merely crosses it covers nothing
                if (track.distanceMetres(point) <= FOLLOW_THRESHOLD_METRES) {
                    samples.add(point);
                }
            }
        }
        return shareCovered(track, samples);
    }

    /** Returns whether (nearly) all of the ways in {@code path} lie on the track. */
    public boolean followsPath(List<Way> path) {
        double share = followShare(path);
        return !Double.isNaN(share) && share >= PATH_FOLLOW_SHARE;
    }

    /** Returns the distance of the middle of the stretch {@code a}-{@code b} from the track, in metres. */
    public double edgeDeviation(LatLon a, LatLon b) {
        return track.distanceMetres(interpolate(a, b, 0.5));
    }

    /** Returns how far along the track {@code b} is compared to {@code a}: negative when going against it. */
    public double progressDelta(LatLon a, LatLon b) {
        return track.progressMetres(b) - track.progressMetres(a);
    }

    private static final double MIN_DIRECTION_METRES = 30.0;
    
    public static final double PATH_FOLLOW_SHARE = 0.8;

    private Walk bestWalk(Way way, Node entry) {
        if (way == null || way.getNodesCount() < 2) {
            return null;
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
        Walk best = null;
        for (int start : starts) {
            for (int step : new int[] {1, -1}) {
                Walk walk = walkAlong(nodes, start, step);
                if (walk != null && (best == null || walk.mean() < best.mean())) {
                    best = walk;
                }
            }
        }
        return best;
    }

    private Walk walkAlong(List<Node> nodes, int start, int step) {
        int next = start + step;
        if (next < 0 || next >= nodes.size() || !nodes.get(start).isLatLonKnown()) {
            return null;
        }
        double sum = 0;
        int count = 0;
        double walked = 0;
        LatLon from = nodes.get(start).getCoor();
        LatLon first = from;
        LatLon last = from;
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
                last = interpolate(from, to, fraction);
                sum += track.distanceMetres(last);
                count++;
            }
            walked += length;
            from = to;
        }
        double progress = track.progressMetres(last) - track.progressMetres(first);
        return new Walk(sum / count, progress, Math.min(walked, LOOKAHEAD_METRES));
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

    /**
     * Like {@link #downloadPieces(Area, double, double)}, for the stretch of the track from {@code fromMetres} to
     * {@code toMetres} along it only.
     */
    public List<Bounds> downloadPieces(Area covered, double fromMetres, double toMetres, double pieceMetres,
            double bufferMetres) {
        List<LatLon> points = track.points();
        List<LatLon> stretch = new ArrayList<>();
        double along = 0;
        for (int i = 0; i < points.size(); i++) {
            if (i > 0) {
                along += points.get(i - 1).greatCircleDistance(points.get(i));
            }
            if (along >= fromMetres && along <= toMetres) {
                if (stretch.isEmpty() && i > 0) {
                    stretch.add(points.get(i - 1));
                }
                stretch.add(points.get(i));
            } else if (along > toMetres) {
                stretch.add(points.get(i));
                break;
            }
        }
        List<Bounds> result = new ArrayList<>();
        for (List<LatLon> run : uncoveredRuns(stretch, covered, bufferMetres)) {
            result.addAll(splitIntoPieces(run, pieceMetres, bufferMetres));
        }
        return result;
    }

    /** How often the track is checked for being downloaded already. */
    static final double COVERAGE_SAMPLE_METRES = 10;

    /**
     * The stretches of {@code points} that are not downloaded yet: a point counts as downloaded when the square of
     * {@code bufferMetres} around it lies inside {@code covered}. Checking points rather than whole pieces means a
     * second run asks only for what is really missing, however the pieces of the first run were cut.
     */
    static List<List<LatLon>> uncoveredRuns(List<LatLon> points, Area covered, double bufferMetres) {
        List<List<LatLon>> runs = new ArrayList<>();
        if (points == null || points.isEmpty()) {
            return runs;
        }
        List<LatLon> run = new ArrayList<>();
        for (LatLon p : densify(points, COVERAGE_SAMPLE_METRES)) {
            // a little less than the buffer: a square exactly on the edge of the downloaded area counts as inside
            if (covered != null && covered.contains(toBounds(startBox(p), bufferMetres * 0.9).asRect())) {
                if (!run.isEmpty()) {
                    runs.add(run);
                    run = new ArrayList<>();
                }
            } else {
                run.add(p);
            }
        }
        if (!run.isEmpty()) {
            runs.add(run);
        }
        return runs;
    }

    /** Returns the points with extra points in between, so that no two are more than {@code step} metres apart. */
    static List<LatLon> densify(List<LatLon> points, double step) {
        List<LatLon> out = new ArrayList<>();
        out.add(points.get(0));
        for (int i = 1; i < points.size(); i++) {
            LatLon a = points.get(i - 1);
            LatLon b = points.get(i);
            int n = (int) Math.ceil(a.greatCircleDistance(b) / step);
            for (int k = 1; k <= n; k++) {
                out.add(interpolate(a, b, (double) k / n));
            }
        }
        return out;
    }

    public List<Bounds> downloadPieces(Area covered) {
        return downloadPieces(covered, DEFAULT_PIECE_METRES, DEFAULT_PIECE_BUFFER_METRES);
    }

    static List<Bounds> splitIntoPieces(List<LatLon> points, double pieceMetres, double bufferMetres) {
        if (points == null || points.isEmpty()) {
            return new ArrayList<>();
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
