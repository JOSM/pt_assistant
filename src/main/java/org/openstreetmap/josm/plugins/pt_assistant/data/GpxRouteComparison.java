// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.gpx.GpxData;
import org.openstreetmap.josm.data.gpx.IGpxTrack;
import org.openstreetmap.josm.data.gpx.IGpxTrackSegment;
import org.openstreetmap.josm.data.gpx.WayPoint;
import org.openstreetmap.josm.io.GpxReader;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.PathEntry;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.Route;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.StopCall;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.WayOccurrence;
import org.xml.sax.SAXException;

/**
 * Compares composed bus route relations against GPX tracks (e.g. generated from GTFS shapes).
 */
public final class GpxRouteComparison {
    public static final double DEFAULT_WAY_THRESHOLD_METRES = 25.0;
    public static final double DEFAULT_STOP_THRESHOLD_METRES = 50.0;
    private static final double ORDER_TOLERANCE_METRES = 25.0;

    private GpxRouteComparison() {
    }

    public static final class TrackEntry {
        private final String name;
        private final List<LatLon> points;
        private final double lengthMetres;

        public TrackEntry(String name, List<LatLon> points) {
            this.name = name == null || name.isEmpty() ? "GPX track" : name;
            this.points = Collections.unmodifiableList(new ArrayList<>(points));
            this.lengthMetres = polylineLength(this.points);
        }

        public String name() {
            return name;
        }

        public List<LatLon> points() {
            return points;
        }

        public double lengthMetres() {
            return lengthMetres;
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
        private final List<List<LatLon>> uncoveredGpxSegments;
        private final List<StopIssue> stopIssues;

        ComparisonResult(Relation relation, TrackEntry track, boolean reversed, boolean hasGaps,
                double osmLengthMetres, double gpxLengthMetres, double maxDeviationMetres,
                double medianDeviationMetres, List<Way> divergingWays,
                List<List<LatLon>> uncoveredGpxSegments, List<StopIssue> stopIssues) {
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

        public List<List<LatLon>> uncoveredGpxSegments() {
            return uncoveredGpxSegments;
        }

        public List<StopIssue> stopIssues() {
            return stopIssues;
        }
    }

    public static List<TrackEntry> extractTracks(GpxData gpxData, String fallbackName) {
        if (gpxData == null) {
            return Collections.emptyList();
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
                result.add(new TrackEntry(name, points));
            }
            index++;
        }
        return result;
    }

    public static List<TrackEntry> loadTracksFromFile(File file) throws IOException, SAXException {
        if (file == null || !file.isFile()) {
            return Collections.emptyList();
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

    public static List<ComparisonResult> compare(ComposedBusRoutes composed, List<TrackEntry> tracks,
            double wayThresholdMetres, double stopThresholdMetres) {
        if (composed == null || tracks == null || tracks.isEmpty()) {
            return Collections.emptyList();
        }
        List<ComparisonResult> results = new ArrayList<>();
        for (Route route : composed.routes()) {
            List<WayOccurrence> occurrences = flattenWays(route);
            List<LatLon> osmPoints = routePolyline(occurrences);
            if (osmPoints.size() < 2) {
                continue;
            }
            TrackEntry best = selectBestTrack(route.relation(), osmPoints, tracks);
            if (best != null) {
                results.add(compareRoute(route, occurrences, osmPoints, best, wayThresholdMetres, stopThresholdMetres));
            }
        }
        return results;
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
                dists[i] = distanceAlongPolyline(samples.get(i), gpx).distance;
            }
            double medianDist = median(dists);
            double score = medianDist + 0.25 * endpointScore;
            if (ref != null && !ref.isEmpty() && track.name().contains(ref)) {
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
            List<LatLon> osmPoints, TrackEntry track, double wayThresholdMetres, double stopThresholdMetres) {
        List<LatLon> gpx = track.points();
        LatLon osmStart = osmPoints.get(0);
        LatLon osmEnd = osmPoints.get(osmPoints.size() - 1);
        double forwardEnds = osmStart.greatCircleDistance(gpx.get(0))
                + osmEnd.greatCircleDistance(gpx.get(gpx.size() - 1));
        double reverseEnds = osmStart.greatCircleDistance(gpx.get(gpx.size() - 1))
                + osmEnd.greatCircleDistance(gpx.get(0));
        boolean reversed = reverseEnds + 50.0 < forwardEnds;

        boolean hasGaps = detectGaps(occurrences);
        Set<Way> divergingWays = new LinkedHashSet<>();
        List<Double> pointDistances = new ArrayList<>();
        double maxDev = 0;

        for (WayOccurrence occurrence : occurrences) {
            List<LatLon> wayCoords = wayCoordinates(occurrence);
            if (wayCoords.isEmpty()) {
                continue;
            }
            boolean diverges = false;
            for (int i = 0; i < wayCoords.size(); i++) {
                LatLon pt = wayCoords.get(i);
                double d = distanceAlongPolyline(pt, gpx).distance;
                pointDistances.add(d);
                if (d > maxDev) {
                    maxDev = d;
                }
                if (d > wayThresholdMetres) {
                    diverges = true;
                }
                if (i > 0) {
                    LatLon mid = new LatLon((wayCoords.get(i - 1).lat() + pt.lat()) / 2.0,
                            (wayCoords.get(i - 1).lon() + pt.lon()) / 2.0);
                    double dm = distanceAlongPolyline(mid, gpx).distance;
                    if (dm > maxDev) {
                        maxDev = dm;
                    }
                    if (dm > wayThresholdMetres) {
                        diverges = true;
                    }
                }
            }
            if (diverges) {
                divergingWays.add(occurrence.way());
            }
        }

        List<List<LatLon>> uncovered = findUncoveredSegments(gpx, osmPoints, wayThresholdMetres);
        List<StopIssue> stopIssues = checkStops(route, gpx, stopThresholdMetres);
        double medianDev = median(pointDistances.stream().mapToDouble(Double::doubleValue).toArray());

        return new ComparisonResult(route.relation(), track, reversed, hasGaps,
                polylineLength(osmPoints), track.lengthMetres(), maxDev, medianDev,
                new ArrayList<>(divergingWays), uncovered, stopIssues);
    }

    private static List<List<LatLon>> findUncoveredSegments(List<LatLon> gpx, List<LatLon> osmPoints,
            double thresholdMetres) {
        List<List<LatLon>> segments = new ArrayList<>();
        List<LatLon> current = new ArrayList<>();
        boolean hasOffRoute = false;
        for (int i = 0; i < gpx.size(); i++) {
            LatLon pt = gpx.get(i);
            double d = distanceAlongPolyline(pt, osmPoints).distance;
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

    private static List<StopIssue> checkStops(Route route, List<LatLon> gpx, double stopThresholdMetres) {
        List<StopIssue> issues = new ArrayList<>();
        double lastProgress = -1;
        for (StopCall call : route.stops()) {
            OsmPrimitive primitive = call.member().getMember();
            LatLon coor = null;
            if (primitive instanceof Node && ((Node) primitive).isLatLonKnown()) {
                coor = ((Node) primitive).getCoor();
            } else if (primitive.isUsable() && primitive.getBBox().isValid()) {
                coor = primitive.getBBox().getCenter();
            } else if (call.node() != null && call.node().isLatLonKnown()) {
                coor = call.node().getCoor();
            }
            if (coor == null) {
                continue;
            }
            ProjectionResult proj = distanceAlongPolyline(coor, gpx);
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

    private static double polylineLength(List<LatLon> points) {
        double total = 0;
        for (int i = 1; i < points.size(); i++) {
            total += points.get(i - 1).greatCircleDistance(points.get(i));
        }
        return total;
    }

    private static final class ProjectionResult {
        private final double distance;
        private final double progress;

        private ProjectionResult(double distance, double progress) {
            this.distance = distance;
            this.progress = progress;
        }
    }

    private static ProjectionResult distanceAlongPolyline(LatLon point, List<LatLon> polyline) {
        double bestDist = Double.POSITIVE_INFINITY;
        double bestProgress = 0;
        double cumulative = 0;
        double scale = Math.cos(Math.toRadians(point.lat()));
        for (int i = 1; i < polyline.size(); i++) {
            LatLon a = polyline.get(i - 1);
            LatLon b = polyline.get(i);
            double segLen = a.greatCircleDistance(b);
            double dx = (b.lon() - a.lon()) * scale;
            double dy = b.lat() - a.lat();
            double lenSq = dx * dx + dy * dy;
            double t = lenSq == 0 ? 0
                    : Math.max(0, Math.min(1, ((point.lon() - a.lon()) * scale * dx + (point.lat() - a.lat()) * dy) / lenSq));
            LatLon proj = new LatLon(a.lat() + t * (b.lat() - a.lat()), a.lon() + t * (b.lon() - a.lon()));
            double d = point.greatCircleDistance(proj);
            if (d < bestDist) {
                bestDist = d;
                bestProgress = cumulative + t * segLen;
            }
            cumulative += segLen;
        }
        return new ProjectionResult(bestDist, bestProgress);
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
