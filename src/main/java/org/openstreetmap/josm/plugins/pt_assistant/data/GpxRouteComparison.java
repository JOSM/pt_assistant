// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.gpx.GpxData;
import org.openstreetmap.josm.data.gpx.IGpxTrack;
import org.openstreetmap.josm.data.gpx.IGpxTrackSegment;
import org.openstreetmap.josm.data.gpx.WayPoint;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.io.GpxReader;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.PathEntry;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.Route;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.StopCall;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.WayOccurrence;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsGpxBuilder;
import org.xml.sax.SAXException;

/**
 * Compares composed bus route relations against GPX tracks (e.g. generated from GTFS shapes).
 *
 * <p>Matching prioritizes relations with explicit tags pointing to a track
 * ({@code gtfs:shape_id} or {@code converted_by}), then falls back to spatial matching
 * restricted to a limited bounding box around the loaded GPX tracks.
 */
public final class GpxRouteComparison {
    public static final double DEFAULT_WAY_THRESHOLD_METRES = 25.0;
    public static final double DEFAULT_STOP_THRESHOLD_METRES = 50.0;
    public static final double DEFAULT_BBOX_BUFFER_METRES = 500.0;
    /**
     * A way lies off the track when less than this share of the part the route takes is within the way threshold of
     * the track: a way that only cuts a corner of a coarse GTFS shape diverges, but is not off the track.
     */
    public static final double OFF_TRACK_MAX_MATCHED_SHARE = 0.5;
    private static final double SAMPLE_STEP_METRES = 5.0;
    private static final double MAX_SPATIAL_MATCH_MEDIAN_METRES = 500.0;
    private static final double ORDER_TOLERANCE_METRES = 25.0;
    private static final double METRES_PER_DEGREE_LAT = 111_320.0;
    private static final Pattern PAREN_TOKEN = Pattern.compile("\\(([^()]+)\\)\\s*$");

    private GpxRouteComparison() {
    }

    public static final class TrackEntry {
        private final String name;
        private final String feed;
        private final String shapeIdHint;
        private final List<LatLon> points;
        private final IndexedPolyline indexed;
        private final BBox bbox;

        public TrackEntry(String name, List<LatLon> points) {
            this(name, points, null);
        }

        /**
         * Creates a track.
         *
         * @param name the name of the track
         * @param points its points
         * @param feed the id of the operator profile of the GTFS feed it is from, or null if it is not from a feed
         */
        public TrackEntry(String name, List<LatLon> points, String feed) {
            this.name = name == null || name.isEmpty() ? "GPX track" : name;
            this.feed = feed;
            this.shapeIdHint = extractShapeIdHint(this.name);
            this.points = Collections.unmodifiableList(new ArrayList<>(points));
            this.indexed = new IndexedPolyline(this.points);
            this.bbox = computeBBox(this.points);
        }

        public String name() {
            return name;
        }

        /**
         * Returns the id of the operator profile of the GTFS feed this track is from, or null if that is not known.
         * It stays the same when a new edition of the feed is used.
         */
        public String feed() {
            return feed;
        }

        public String shapeIdHint() {
            return shapeIdHint;
        }

        public List<LatLon> points() {
            return points;
        }

        public double lengthMetres() {
            return indexed.totalLength;
        }

        public BBox bbox() {
            return bbox;
        }

        /** Returns the distance in metres from {@code point} to the nearest part of this track. */
        public double distanceMetres(LatLon point) {
            return indexed.project(point).distance;
        }

        /** Returns how far along this track, in metres from its start, the point nearest to {@code point} lies. */
        public double progressMetres(LatLon point) {
            return indexed.project(point).progress;
        }

        /**
         * Returns how far along this track, in metres from its start, it passes {@code point}: more than one place
         * for a road that is driven twice. One time that it passes can give several places next to each other.
         *
         * @param point the point
         * @param within how close to the point the track has to come, in metres
         * @return the places in ascending order
         */
        public List<Double> passesMetres(LatLon point, double within) {
            return indexed.passes(point, within);
        }

        private IndexedPolyline indexed() {
            return indexed;
        }

        private static String extractShapeIdHint(String trackName) {
            Matcher m = PAREN_TOKEN.matcher(trackName);
            return m.find() ? m.group(1).trim() : "";
        }
    }

    public static final class StopIssue {
        private final OsmPrimitive stop;
        private final double distanceMetres;
        private final boolean outOfOrder;

        StopIssue(OsmPrimitive stop, double distanceMetres, boolean outOfOrder) {
            this.stop = stop;
            this.distanceMetres = distanceMetres;
            this.outOfOrder = outOfOrder;
        }

        public OsmPrimitive stop() {
            return stop;
        }

        public double distanceMetres() {
            return distanceMetres;
        }

        public boolean outOfOrder() {
            return outOfOrder;
        }
    }

    /**
     * A point of a route that is too far from the track.
     *
     * @param at the point
     * @param metres how far it is from the track
     */
    public record OffPoint(LatLon at, double metres) {
    }

    public static final class ComparisonResult {
        private final Relation relation;
        private final TrackEntry track;
        private final boolean reversed;
        private final boolean hasGaps;
        private final double osmLengthMetres;
        private final double gpxLengthMetres;
        private final double maxDeviationMetres;
        private final double medianDeviationMetres;
        private final List<Way> divergingWays;
        private List<Way> offTrackWays = List.of();
        private Map<Way, List<OffPoint>> offPoints = Map.of();
        private final List<List<LatLon>> uncoveredGpxSegments;
        private final List<StopIssue> stopIssues;
        private final boolean fromCachedShape;

        ComparisonResult(Relation relation, TrackEntry track, boolean reversed, boolean hasGaps,
                double osmLengthMetres, double gpxLengthMetres, double maxDeviationMetres,
                double medianDeviationMetres, List<Way> divergingWays,
                List<List<LatLon>> uncoveredGpxSegments, List<StopIssue> stopIssues) {
            this(relation, track, reversed, hasGaps, osmLengthMetres, gpxLengthMetres, maxDeviationMetres,
                medianDeviationMetres, divergingWays, uncoveredGpxSegments, stopIssues, false);
        }

        ComparisonResult(Relation relation, TrackEntry track, boolean reversed, boolean hasGaps,
                double osmLengthMetres, double gpxLengthMetres, double maxDeviationMetres,
                double medianDeviationMetres, List<Way> divergingWays,
                List<List<LatLon>> uncoveredGpxSegments, List<StopIssue> stopIssues, boolean fromCachedShape) {
            this.fromCachedShape = fromCachedShape;
            this.relation = relation;
            this.track = track;
            this.reversed = reversed;
            this.hasGaps = hasGaps;
            this.osmLengthMetres = osmLengthMetres;
            this.gpxLengthMetres = gpxLengthMetres;
            this.maxDeviationMetres = maxDeviationMetres;
            this.medianDeviationMetres = medianDeviationMetres;
            this.divergingWays = Collections.unmodifiableList(divergingWays);
            this.uncoveredGpxSegments = Collections.unmodifiableList(uncoveredGpxSegments);
            this.stopIssues = Collections.unmodifiableList(stopIssues);
        }

        public Relation relation() {
            return relation;
        }

        public TrackEntry track() {
            return track;
        }

        public boolean reversed() {
            return reversed;
        }

        public boolean hasGaps() {
            return hasGaps;
        }

        public double osmLengthMetres() {
            return osmLengthMetres;
        }

        public double gpxLengthMetres() {
            return gpxLengthMetres;
        }

        public double maxDeviationMetres() {
            return maxDeviationMetres;
        }

        public double medianDeviationMetres() {
            return medianDeviationMetres;
        }

        public List<Way> divergingWays() {
            return divergingWays;
        }

        /**
         * Returns the diverging ways that lie mostly away from the track: less than
         * {@link #OFF_TRACK_MAX_MATCHED_SHARE} of the part the route takes is near it.
         */
        public List<Way> offTrackWays() {
            return offTrackWays;
        }

        /** Returns where the diverging ways are too far from the track, in the order of the route. */
        public Map<Way, List<OffPoint>> offPoints() {
            return offPoints;
        }

        public List<List<LatLon>> uncoveredGpxSegments() {
            return uncoveredGpxSegments;
        }

        public List<StopIssue> stopIssues() {
            return stopIssues;
        }

        /**
         * Returns whether the route's ways were not loaded and its stored approximate shape was compared instead;
         * then no diverging ways are known.
         */
        public boolean fromCachedShape() {
            return fromCachedShape;
        }
    }

    /**
     * A route's line: its ways chained in member order, as the comparison sees it.
     *
     * @param points the coordinates of the line, in order
     * @param hasGaps whether consecutive ways of the route do not join up somewhere
     */
    public record OsmShape(List<LatLon> points, boolean hasGaps) {
    }

    /**
     * Returns the route's line as {@link #compare} sees it, or null if one of its ways (other than platforms) is
     * not loaded completely. Call while holding the data set's read lock or on the EDT.
     */
    public static OsmShape osmShape(Relation relation) {
        for (RelationMember m : relation.getMembers()) {
            if (m.isWay() && !m.getRole().startsWith("platform") && !m.getRole().startsWith("stop")) {
                Way w = m.getWay();
                if (w.isIncomplete() || w.getNodes().stream().anyMatch(n -> !n.isLatLonKnown())) {
                    return null;
                }
            }
        }
        ComposedBusRoutes composed = ComposedBusRoutes.buildAllPtRoutes(List.of(relation));
        if (composed.routes().size() != 1) {
            return null;
        }
        List<WayOccurrence> occurrences = flattenWays(composed.routes().get(0));
        List<LatLon> points = routePolyline(occurrences);
        return points.size() < 2 ? null : new OsmShape(points, detectGaps(occurrences));
    }

    public static List<TrackEntry> extractTracks(GpxData gpxData, String fallbackName) {
        if (gpxData == null) {
            return new ArrayList<>();
        }
        List<TrackEntry> result = new ArrayList<>();
        int index = 1;
        for (IGpxTrack track : gpxData.getTracks()) {
            List<LatLon> points = new ArrayList<>();
            for (IGpxTrackSegment segment : track.getSegments()) {
                for (WayPoint wp : segment.getWayPoints()) {
                    LatLon coor = wp.getCoor();
                    if (coor != null && coor.isValid()) {
                        points.add(coor);
                    }
                }
            }
            if (points.size() >= 2) {
                String attrName = track.getString("name");
                String name = attrName != null && !attrName.isEmpty() ? attrName : fallbackName + " #" + index;
                result.add(new TrackEntry(name, points, GtfsGpxBuilder.feedOf(track)));
            }
            index++;
        }
        return result;
    }

    public static List<TrackEntry> loadTracksFromFile(File file) throws IOException, SAXException {
        if (file == null || !file.isFile()) {
            return new ArrayList<>();
        }
        String lower = file.getName().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".zip")) {
            List<TrackEntry> tracks = new ArrayList<>();
            try (ZipInputStream zis = new ZipInputStream(new FileInputStream(file))) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    if (!entry.isDirectory() && entry.getName().toLowerCase(Locale.ROOT).endsWith(".gpx")) {
                        tracks.addAll(parseGpxStream(new NonClosingInputStream(zis), entry.getName()));
                    }
                    zis.closeEntry();
                }
            }
            return tracks;
        }
        try (InputStream in = new FileInputStream(file)) {
            return parseGpxStream(in, file.getName());
        }
    }

    private static List<TrackEntry> parseGpxStream(InputStream in, String fallbackName)
            throws IOException, SAXException {
        GpxReader reader = new GpxReader(in);
        reader.parse(false);
        return extractTracks(reader.getGpxData(), fallbackName);
    }

    /**
     * Selects candidate route relations from {@code data} that either have tags explicitly
     * pointing to one of {@code tracks} ({@code gtfs:shape_id} / {@code converted_by}) or
     * whose bounding box intersects the buffered union bounding box of {@code tracks}.
     */
    public static List<Relation> filterCandidateRelations(
            DataSet data, List<TrackEntry> tracks, double bboxBufferMetres) {
        if (data == null || tracks == null || tracks.isEmpty()) {
            return new ArrayList<>();
        }
        BBox unionBox = bufferedUnionBBox(tracks, bboxBufferMetres);
        List<Relation> tagged = new ArrayList<>();
        List<Relation> spatial = new ArrayList<>();

        for (Relation r : data.getRelations()) {
            if (r.isDeleted() || r.isIncomplete() || !"route".equals(r.get("type"))) {
                continue;
            }
            if (findTagMatchedTrack(r, tracks) != null) {
                tagged.add(r);
                continue;
            }
            if (unionBox != null && relationIntersectsBBox(r, unionBox)) {
                spatial.add(r);
            }
        }
        List<Relation> combined = new ArrayList<>(tagged.size() + spatial.size());
        combined.addAll(tagged);
        combined.addAll(spatial);
        return combined;
    }

    public static List<ComparisonResult> compare(ComposedBusRoutes composed, List<TrackEntry> tracks,
            double wayThresholdMetres, double stopThresholdMetres) {
        return compare(composed, tracks, wayThresholdMetres, stopThresholdMetres, DEFAULT_BBOX_BUFFER_METRES);
    }

    public static List<ComparisonResult> compare(ComposedBusRoutes composed, List<TrackEntry> tracks,
            double wayThresholdMetres, double stopThresholdMetres, double bboxBufferMetres) {
        return compare(composed, tracks, wayThresholdMetres, stopThresholdMetres, bboxBufferMetres, null);
    }

    /**
     * Compares the routes with the tracks, using stored shapes for routes whose ways are not loaded.
     *
     * @param cachedShapes for routes whose ways are not loaded: a stored approximate shape (e.g. from the OSM
     * cache), or null if there is none; may be null itself
     */
    public static List<ComparisonResult> compare(ComposedBusRoutes composed, List<TrackEntry> tracks,
            double wayThresholdMetres, double stopThresholdMetres, double bboxBufferMetres,
            Function<Relation, OsmShape> cachedShapes) {
        if (composed == null || tracks == null || tracks.isEmpty()) {
            return new ArrayList<>();
        }

        Map<TrackEntry, BBox> bufferedTrackBoxes = new HashMap<>(tracks.size());
        for (TrackEntry t : tracks) {
            bufferedTrackBoxes.put(t, expandBBox(t.bbox(), bboxBufferMetres));
        }

        List<ComparisonResult> results = new ArrayList<>();
        Set<Relation> handledRelations = new HashSet<>();

        // Pass 1: routes that already have tags pointing to a GPX track (gtfs:shape_id / converted_by).
        for (Route route : composed.routes()) {
            TrackEntry taggedTrack = findTagMatchedTrack(route.relation(), tracks);
            if (taggedTrack == null) {
                continue;
            }
            List<WayOccurrence> occurrences = flattenWays(route);
            List<LatLon> osmPoints = routePolyline(occurrences);
            OsmShape cached = null;
            if (osmPoints.size() < 2) {
                cached = cachedShapes == null ? null : cachedShapes.apply(route.relation());
                if (cached == null) {
                    continue;
                }
                occurrences = List.of();
                osmPoints = cached.points();
            }
            handledRelations.add(route.relation());
            results.add(compareRoute(route, occurrences, osmPoints, taggedTrack,
                    wayThresholdMetres, stopThresholdMetres, cached));
        }

        // Pass 2: remaining routes filtered to tracks whose buffered BBOX intersects the route BBOX.
        for (Route route : composed.routes()) {
            if (handledRelations.contains(route.relation())) {
                continue;
            }
            List<WayOccurrence> occurrences = flattenWays(route);
            List<LatLon> osmPoints = routePolyline(occurrences);
            OsmShape cached = null;
            if (osmPoints.size() < 2) {
                cached = cachedShapes == null ? null : cachedShapes.apply(route.relation());
                if (cached == null) {
                    continue;
                }
                occurrences = List.of();
                osmPoints = cached.points();
            }
            BBox routeBox = computeBBox(osmPoints);
            List<TrackEntry> nearbyTracks = new ArrayList<>();
            for (TrackEntry t : tracks) {
                BBox trackBox = bufferedTrackBoxes.get(t);
                if (trackBox != null && routeBox != null && routeBox.intersects(trackBox)) {
                    nearbyTracks.add(t);
                }
            }
            if (nearbyTracks.isEmpty()) {
                continue;
            }
            TrackEntry best = selectBestTrack(route.relation(), osmPoints, nearbyTracks);
            if (best != null) {
                results.add(compareRoute(route, occurrences, osmPoints, best,
                        wayThresholdMetres, stopThresholdMetres, cached));
            }
        }
        return results;
    }

    /**
     * Compares a relation with its confirmed reference shape.
     * The selected shape can be outside the route's search bounds.
     */
    public static ComparisonResult compareToTrack(ComposedBusRoutes composed, TrackEntry track,
            double wayThresholdMetres, double stopThresholdMetres) {
        if (composed.routes().size() != 1 || track.points().size() < 2) {
            return null;
        }
        Route route = composed.routes().get(0);
        List<WayOccurrence> occurrences = flattenWays(route);
        List<LatLon> osmPoints = routePolyline(occurrences);
        if (osmPoints.size() < 2) {
            return null;
        }
        return compareRoute(route, occurrences, osmPoints, track, wayThresholdMetres, stopThresholdMetres, null);
    }

    public static TrackEntry findTagMatchedTrack(Relation relation, List<TrackEntry> tracks) {
        if (relation == null || tracks == null || tracks.isEmpty()) {
            return null;
        }
        String shapeId = relation.get("gtfs:shape_id");
        if (shapeId != null && !shapeId.isBlank()) {
            String trimmed = shapeId.trim();
            // Pass 1: exact shapeIdHint match takes priority.
            for (TrackEntry t : tracks) {
                if (trimmed.equals(t.shapeIdHint())) {
                    return t;
                }
            }
            // Pass 2: token-boundary match in track name (so "12" never matches "112").
            for (TrackEntry t : tracks) {
                if (matchesExactToken(t.name(), trimmed)) {
                    return t;
                }
            }
        }
        String convertedBy = relation.get("converted_by");
        if (convertedBy != null && !convertedBy.isBlank()) {
            String trimmed = convertedBy.trim().toLowerCase(Locale.ROOT);
            String base = trimmed.endsWith(".gpx") ? trimmed.substring(0, trimmed.length() - 4) : trimmed;
            for (TrackEntry t : tracks) {
                if (matchesConvertedByName(t.name(), trimmed, base)) {
                    return t;
                }
            }
        }
        return null;
    }

    public static boolean matchesExactToken(String text, String token) {
        if (text == null || text.isEmpty() || token == null || token.isEmpty()) {
            return false;
        }
        int from = 0;
        while (true) {
            int idx = text.indexOf(token, from);
            if (idx < 0) {
                return false;
            }
            boolean leftOk = idx == 0 || !isTokenChar(text.charAt(idx - 1));
            int end = idx + token.length();
            boolean rightOk = end == text.length() || !isTokenChar(text.charAt(end));
            if (leftOk && rightOk) {
                return true;
            }
            from = idx + 1;
        }
    }

    public static boolean matchesConvertedByName(String candidate, String fullLower, String baseLower) {
        if (candidate == null || candidate.isBlank()) {
            return false;
        }
        String lower = candidate.trim().toLowerCase(Locale.ROOT);
        String candBase = lower.endsWith(".gpx") ? lower.substring(0, lower.length() - 4) : lower;
        return lower.equals(fullLower) || candBase.equals(baseLower) || matchesExactToken(lower, baseLower);
    }

    private static boolean isTokenChar(char ch) {
        return Character.isLetterOrDigit(ch);
    }

    private static TrackEntry selectBestTrack(Relation relation, List<LatLon> osmPoints, List<TrackEntry> tracks) {
        LatLon osmStart = osmPoints.get(0);
        LatLon osmEnd = osmPoints.get(osmPoints.size() - 1);
        List<LatLon> samples = samplePoints(osmPoints, 25);
        String ref = relation.get("ref");
        String to = relation.get("to");

        TrackEntry best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (TrackEntry track : tracks) {
            List<LatLon> gpx = track.points();
            LatLon gpxStart = gpx.get(0);
            LatLon gpxEnd = gpx.get(gpx.size() - 1);
            double forwardEnds = osmStart.greatCircleDistance(gpxStart) + osmEnd.greatCircleDistance(gpxEnd);
            double reverseEnds = osmStart.greatCircleDistance(gpxEnd) + osmEnd.greatCircleDistance(gpxStart);
            double endpointScore = Math.min(forwardEnds, reverseEnds);

            double[] dists = new double[samples.size()];
            for (int i = 0; i < samples.size(); i++) {
                dists[i] = track.indexed().project(samples.get(i)).distance;
            }
            double medianDist = median(dists);
            if (medianDist > MAX_SPATIAL_MATCH_MEDIAN_METRES) {
                continue;
            }
            double score = medianDist + 0.25 * endpointScore;
            if (ref != null && !ref.isEmpty() && matchesExactToken(track.name(), ref)) {
                score -= 20.0;
            }
            if (to != null && !to.isEmpty() && track.name().toLowerCase(Locale.ROOT)
                    .contains(to.toLowerCase(Locale.ROOT))) {
                score -= 30.0;
            }
            if (score < bestScore) {
                bestScore = score;
                best = track;
            }
        }
        return best;
    }

    private static ComparisonResult compareRoute(Route route, List<WayOccurrence> occurrences,
            List<LatLon> osmPoints, TrackEntry track, double wayThresholdMetres, double stopThresholdMetres,
            OsmShape cached) {
        List<LatLon> gpx = track.points();
        IndexedPolyline gpxIndexed = track.indexed();
        IndexedPolyline osmIndexed = new IndexedPolyline(osmPoints);

        LatLon osmStart = osmPoints.get(0);
        LatLon osmEnd = osmPoints.get(osmPoints.size() - 1);
        double forwardEnds = osmStart.greatCircleDistance(gpx.get(0))
                + osmEnd.greatCircleDistance(gpx.get(gpx.size() - 1));
        double reverseEnds = osmStart.greatCircleDistance(gpx.get(gpx.size() - 1))
                + osmEnd.greatCircleDistance(gpx.get(0));
        boolean reversed = reverseEnds + 50.0 < forwardEnds;

        boolean hasGaps = cached != null ? cached.hasGaps() : detectGaps(occurrences);
        Set<Way> divergingWays = new LinkedHashSet<>();
        Map<Way, List<OffPoint>> offPoints = new LinkedHashMap<>();
        Set<Way> offTrack = new LinkedHashSet<>();
        List<Double> pointDistances = new ArrayList<>();
        double maxDev = 0;
        if (cached != null) {
            // no ways: measure along the stored line, including the middle of each segment
            for (int i = 0; i < osmPoints.size(); i++) {
                LatLon pt = osmPoints.get(i);
                double d = gpxIndexed.project(pt).distance;
                pointDistances.add(d);
                maxDev = Math.max(maxDev, d);
                if (i > 0) {
                    LatLon mid = new LatLon((osmPoints.get(i - 1).lat() + pt.lat()) / 2.0,
                            (osmPoints.get(i - 1).lon() + pt.lon()) / 2.0);
                    maxDev = Math.max(maxDev, gpxIndexed.project(mid).distance);
                }
            }
        }

        for (WayOccurrence occurrence : occurrences) {
            List<LatLon> wayCoords = wayCoordinates(occurrence);
            if (wayCoords.isEmpty()) {
                continue;
            }
            List<OffPoint> off = new ArrayList<>();
            for (int i = 0; i < wayCoords.size(); i++) {
                LatLon pt = wayCoords.get(i);
                double d = gpxIndexed.project(pt).distance;
                pointDistances.add(d);
                if (d > maxDev) {
                    maxDev = d;
                }
                if (i > 0) {
                    LatLon mid = new LatLon((wayCoords.get(i - 1).lat() + pt.lat()) / 2.0,
                            (wayCoords.get(i - 1).lon() + pt.lon()) / 2.0);
                    double dm = gpxIndexed.project(mid).distance;
                    if (dm > maxDev) {
                        maxDev = dm;
                    }
                    if (dm > wayThresholdMetres) {
                        off.add(new OffPoint(mid, dm));
                    }
                }
                if (d > wayThresholdMetres) {
                    off.add(new OffPoint(pt, d));
                }
            }
            if (!off.isEmpty()) {
                offPoints.computeIfAbsent(occurrence.way(), way -> new ArrayList<>()).addAll(off);
                divergingWays.add(occurrence.way());
                if (matchedShare(wayCoords, gpxIndexed, wayThresholdMetres) < OFF_TRACK_MAX_MATCHED_SHARE) {
                    offTrack.add(occurrence.way());
                }
            }
        }

        List<List<LatLon>> uncovered = findUncoveredSegments(gpx, osmIndexed, wayThresholdMetres);
        List<StopIssue> stopIssues = checkStops(route, gpxIndexed, stopThresholdMetres);
        double medianDev = median(pointDistances.stream().mapToDouble(Double::doubleValue).toArray());

        ComparisonResult result = new ComparisonResult(route.relation(), track, reversed, hasGaps,
                osmIndexed.totalLength, track.lengthMetres(), maxDev, medianDev,
                new ArrayList<>(divergingWays), uncovered, stopIssues, cached != null);
        // a way the route takes more than once is off the track only if it is each time
        divergingWays.forEach(w -> {
            if (!offTrack.contains(w)) {
                return;
            }
            for (WayOccurrence o : occurrences) {
                List<LatLon> coords = o.way() == w ? wayCoordinates(o) : List.of();
                if (coords.size() >= 2
                        && matchedShare(coords, gpxIndexed, wayThresholdMetres) >= OFF_TRACK_MAX_MATCHED_SHARE) {
                    offTrack.remove(w);
                    return;
                }
            }
        });
        result.offTrackWays = List.copyOf(offTrack);
        result.offPoints = Collections.unmodifiableMap(offPoints);
        return result;
    }

    /** Returns the share of the line's length that lies within {@code thresholdMetres} of the track. */
    public static double followShare(List<LatLon> line, TrackEntry track, double thresholdMetres) {
        return matchedShare(line, track.indexed(), thresholdMetres);
    }

    /** Returns the share of the line's length that lies within {@code threshold} metres of the track. */
    private static double matchedShare(List<LatLon> line, IndexedPolyline track, double threshold) {
        double total = 0;
        double matched = 0;
        for (int i = 1; i < line.size(); i++) {
            LatLon a = line.get(i - 1);
            LatLon b = line.get(i);
            double length = a.greatCircleDistance(b);
            if (length <= 0) {
                continue;
            }
            int steps = Math.max(1, (int) Math.ceil(length / SAMPLE_STEP_METRES));
            for (int k = 0; k < steps; k++) {
                double f = (k + 0.5) / steps;
                LatLon at = new LatLon(a.lat() + (b.lat() - a.lat()) * f, a.lon() + (b.lon() - a.lon()) * f);
                if (track.project(at).distance <= threshold) {
                    matched += length / steps;
                }
            }
            total += length;
        }
        return total <= 0 ? 1 : matched / total;
    }

    /**
     * Returns the route's members without the given ways; members with a stop or platform role stay, as a platform
     * can be drawn as a way.
     */
    public static List<RelationMember> membersWithout(Relation route, Collection<Way> ways) {
        Set<Way> remove = new HashSet<>(ways);
        List<RelationMember> out = new ArrayList<>(route.getMembersCount());
        for (RelationMember m : route.getMembers()) {
            boolean stopRole = m.getRole().startsWith("platform") || m.getRole().startsWith("stop");
            if (!(m.isWay() && remove.contains(m.getWay()) && !stopRole)) {
                out.add(m);
            }
        }
        return out;
    }

    private static List<List<LatLon>> findUncoveredSegments(List<LatLon> gpx, IndexedPolyline osmIndexed,
            double thresholdMetres) {
        List<List<LatLon>> segments = new ArrayList<>();
        List<LatLon> current = new ArrayList<>();
        boolean hasOffRoute = false;
        for (int i = 0; i < gpx.size(); i++) {
            LatLon pt = gpx.get(i);
            double d = osmIndexed.project(pt).distance;
            if (d > thresholdMetres) {
                if (!hasOffRoute && i > 0) {
                    current.add(gpx.get(i - 1));
                }
                current.add(pt);
                hasOffRoute = true;
            } else if (hasOffRoute) {
                current.add(pt);
                if (current.size() >= 2) {
                    segments.add(current);
                }
                current = new ArrayList<>();
                hasOffRoute = false;
            }
        }
        if (hasOffRoute && current.size() >= 2) {
            segments.add(current);
        }
        return segments;
    }

    private static List<StopIssue> checkStops(Route route, IndexedPolyline gpxIndexed, double stopThresholdMetres) {
        List<StopIssue> issues = new ArrayList<>();
        double lastProgress = -1;
        for (StopCall call : route.stops()) {
            OsmPrimitive primitive = call.member().getMember();
            LatLon coor = null;
            if (primitive instanceof Node n && n.isLatLonKnown()) {
                coor = ((Node) primitive).getCoor();
            } else if (primitive.isUsable() && primitive.getBBox().isValid()) {
                coor = primitive.getBBox().getCenter();
            } else if (call.node() != null && call.node().isLatLonKnown()) {
                coor = call.node().getCoor();
            }
            if (coor == null) {
                continue;
            }
            ProjectionResult proj = gpxIndexed.project(coor);
            boolean tooFar = proj.distance > stopThresholdMetres;
            boolean outOfOrder = lastProgress >= 0 && proj.progress + ORDER_TOLERANCE_METRES < lastProgress;
            if (tooFar || outOfOrder) {
                issues.add(new StopIssue(primitive, proj.distance, outOfOrder));
            }
            if (!tooFar && proj.progress > lastProgress) {
                lastProgress = proj.progress;
            }
        }
        return issues;
    }

    private static BBox computeBBox(List<LatLon> points) {
        if (points == null || points.isEmpty()) {
            return null;
        }
        BBox box = new BBox(points.get(0));
        for (int i = 1; i < points.size(); i++) {
            box.add(points.get(i));
        }
        return box;
    }

    private static BBox expandBBox(BBox box, double bufferMetres) {
        if (box == null || !box.isValid()) {
            return null;
        }
        double dLat = bufferMetres / METRES_PER_DEGREE_LAT;
        double midLat = (box.getBottomRightLat() + box.getTopLeftLat()) / 2.0;
        double cosLat = Math.max(0.1, Math.cos(Math.toRadians(midLat)));
        double dLon = bufferMetres / (METRES_PER_DEGREE_LAT * cosLat);
        return new BBox(
                box.getTopLeftLon() - dLon,
                box.getBottomRightLat() - dLat,
                box.getBottomRightLon() + dLon,
                box.getTopLeftLat() + dLat);
    }

    private static BBox bufferedUnionBBox(List<TrackEntry> tracks, double bufferMetres) {
        BBox union = null;
        for (TrackEntry t : tracks) {
            if (t.bbox() != null && t.bbox().isValid()) {
                if (union == null) {
                    union = new BBox(t.bbox());
                } else {
                    union.add(t.bbox());
                }
            }
        }
        return expandBBox(union, bufferMetres);
    }

    private static boolean relationIntersectsBBox(Relation relation, BBox box) {
        for (RelationMember m : relation.getMembers()) {
            OsmPrimitive p = m.getMember();
            if (p != null && p.isUsable() && p.getBBox().isValid() && p.getBBox().intersects(box)) {
                return true;
            }
        }
        return false;
    }

    private static List<WayOccurrence> flattenWays(Route route) {
        List<WayOccurrence> occurrences = new ArrayList<>();
        for (PathEntry entry : route.path()) {
            occurrences.addAll(entry.ways());
        }
        return occurrences;
    }

    private static boolean detectGaps(List<WayOccurrence> occurrences) {
        for (int i = 1; i < occurrences.size(); i++) {
            List<Node> prev = effectiveNodes(occurrences.get(i - 1));
            List<Node> curr = effectiveNodes(occurrences.get(i));
            if (prev.isEmpty() || curr.isEmpty()) {
                return true;
            }
            Node prevEnd = prev.get(prev.size() - 1);
            Node prevStart = prev.get(0);
            Node currStart = curr.get(0);
            Node currEnd = curr.get(curr.size() - 1);
            if (!prevEnd.equals(currStart) && !prevEnd.equals(currEnd)
                    && !prevStart.equals(currStart) && !prevStart.equals(currEnd)) {
                return true;
            }
        }
        return false;
    }

    private static List<Node> effectiveNodes(WayOccurrence occurrence) {
        if (!occurrence.nodes().isEmpty()) {
            return occurrence.nodes();
        }
        return occurrence.way().isIncomplete() ? Collections.emptyList() : occurrence.way().getNodes();
    }

    private static List<LatLon> wayCoordinates(WayOccurrence occurrence) {
        List<Node> nodes = effectiveNodes(occurrence);
        List<LatLon> coords = new ArrayList<>(nodes.size());
        for (Node n : nodes) {
            if (n.isLatLonKnown()) {
                coords.add(n.getCoor());
            }
        }
        return coords;
    }

    private static List<LatLon> routePolyline(List<WayOccurrence> occurrences) {
        List<LatLon> points = new ArrayList<>();
        for (WayOccurrence occurrence : occurrences) {
            for (LatLon coor : wayCoordinates(occurrence)) {
                if (points.isEmpty() || !points.get(points.size() - 1).equals(coor)) {
                    points.add(coor);
                }
            }
        }
        return points;
    }

    private static List<LatLon> samplePoints(List<LatLon> points, int maxSamples) {
        if (points.size() <= maxSamples) {
            return points;
        }
        List<LatLon> sampled = new ArrayList<>(maxSamples);
        for (int i = 0; i < maxSamples; i++) {
            int idx = (int) Math.round(i * (points.size() - 1.0) / (maxSamples - 1.0));
            sampled.add(points.get(idx));
        }
        return sampled;
    }

    private static final class ProjectionResult {
        private final double distance;
        private final double progress;

        private ProjectionResult(double distance, double progress) {
            this.distance = distance;
            this.progress = progress;
        }
    }

    /**
     * Precomputed polyline with per-segment bounding boxes and cumulative lengths
     * for fast point-to-polyline projection without repeated trigonometric calls.
     */
    private static final class IndexedPolyline {
        private final double[] lat;
        private final double[] lon;
        private final double[] cumDist;
        private final double[] segLen;
        private final double[] minLat;
        private final double[] maxLat;
        private final double[] minLon;
        private final double[] maxLon;
        private final double totalLength;

        IndexedPolyline(List<LatLon> points) {
            int n = points.size();
            this.lat = new double[n];
            this.lon = new double[n];
            int segs = Math.max(0, n - 1);
            this.cumDist = new double[segs];
            this.segLen = new double[segs];
            this.minLat = new double[segs];
            this.maxLat = new double[segs];
            this.minLon = new double[segs];
            this.maxLon = new double[segs];

            for (int i = 0; i < n; i++) {
                lat[i] = points.get(i).lat();
                lon[i] = points.get(i).lon();
            }
            double total = 0;
            for (int i = 0; i < segs; i++) {
                cumDist[i] = total;
                double d = points.get(i).greatCircleDistance(points.get(i + 1));
                segLen[i] = d;
                total += d;
                minLat[i] = Math.min(lat[i], lat[i + 1]);
                maxLat[i] = Math.max(lat[i], lat[i + 1]);
                minLon[i] = Math.min(lon[i], lon[i + 1]);
                maxLon[i] = Math.max(lon[i], lon[i + 1]);
            }
            this.totalLength = total;
        }

        ProjectionResult project(LatLon point) {
            double plat = point.lat();
            double plon = point.lon();
            double lonScale = Math.cos(Math.toRadians(plat));
            double mPerDegLon = METRES_PER_DEGREE_LAT * lonScale;

            double bestDistSq = Double.POSITIVE_INFINITY;
            double bestDist = Double.POSITIVE_INFINITY;
            double bestProgress = 0;

            for (int i = 0; i < segLen.length; i++) {
                // Fast segment BBOX rejection in degrees.
                if (bestDist < Double.POSITIVE_INFINITY) {
                    double dLatDeg = bestDist / METRES_PER_DEGREE_LAT;
                    if (plat < minLat[i] - dLatDeg || plat > maxLat[i] + dLatDeg) {
                        continue;
                    }
                    double dLonDeg = bestDist / Math.max(1.0, mPerDegLon);
                    if (plon < minLon[i] - dLonDeg || plon > maxLon[i] + dLonDeg) {
                        continue;
                    }
                }

                double t = nearestOnSegment(i, plon * mPerDegLon, plat * METRES_PER_DEGREE_LAT, mPerDegLon);
                double distSq = distanceSquared(i, t, plon * mPerDegLon, plat * METRES_PER_DEGREE_LAT, mPerDegLon);

                if (distSq < bestDistSq) {
                    bestDistSq = distSq;
                    bestDist = Math.sqrt(distSq);
                    bestProgress = cumDist[i] + t * segLen[i];
                }
            }
            return new ProjectionResult(bestDist, bestProgress);
        }

        /** Returns the nearest point of each segment that comes close enough, as metres along the track. */
        List<Double> passes(LatLon point, double within) {
            double mPerDegLon = METRES_PER_DEGREE_LAT * Math.cos(Math.toRadians(point.lat()));
            double px = point.lon() * mPerDegLon;
            double py = point.lat() * METRES_PER_DEGREE_LAT;
            List<Double> found = new ArrayList<>();
            for (int i = 0; i < segLen.length; i++) {
                double t = nearestOnSegment(i, px, py, mPerDegLon);
                if (distanceSquared(i, t, px, py, mPerDegLon) <= within * within) {
                    found.add(cumDist[i] + t * segLen[i]);
                }
            }
            return found;
        }

        /** Returns where on segment {@code i}, from 0 to 1, the point nearest to a point in metres is. */
        private double nearestOnSegment(int i, double px, double py, double mPerDegLon) {
            double ax = lon[i] * mPerDegLon;
            double ay = lat[i] * METRES_PER_DEGREE_LAT;
            double dx = lon[i + 1] * mPerDegLon - ax;
            double dy = lat[i + 1] * METRES_PER_DEGREE_LAT - ay;
            double lenSq = dx * dx + dy * dy;
            return lenSq == 0 ? 0.0 : Math.max(0.0, Math.min(1.0, ((px - ax) * dx + (py - ay) * dy) / lenSq));
        }

        private double distanceSquared(int i, double t, double px, double py, double mPerDegLon) {
            double ex = px - (lon[i] + t * (lon[i + 1] - lon[i])) * mPerDegLon;
            double ey = py - (lat[i] + t * (lat[i + 1] - lat[i])) * METRES_PER_DEGREE_LAT;
            return ex * ex + ey * ey;
        }
    }

    private static double median(double[] values) {
        if (values.length == 0) {
            return 0;
        }
        double[] copy = values.clone();
        java.util.Arrays.sort(copy);
        int mid = copy.length / 2;
        return copy.length % 2 == 1 ? copy[mid] : (copy[mid - 1] + copy[mid]) / 2.0;
    }

    private static final class NonClosingInputStream extends InputStream {
        private final InputStream delegate;

        private NonClosingInputStream(InputStream delegate) {
            this.delegate = delegate;
        }

        @Override
        public int read() throws IOException {
            return delegate.read();
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            return delegate.read(b, off, len);
        }

        @Override
        public void close() {
            // Keep ZipInputStream open for subsequent entries.
        }
    }
}
