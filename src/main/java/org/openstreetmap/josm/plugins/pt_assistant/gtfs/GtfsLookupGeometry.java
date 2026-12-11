// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.ArrayList;
import java.util.List;

import org.openstreetmap.josm.data.coor.ILatLon;
import org.openstreetmap.josm.data.coor.LatLon;

/** Geographic evidence for an inferred GTFS match. Route segments never join gaps between OSM ways. */
final class GtfsLookupGeometry {
    private static final double METRES_PER_DEGREE = 111_320;
    private static final double NEAR_METRES = 200;
    private static final double SAME_AREA_METRES = 3000;
    private static final double MIN_ROUTE_METRES = 300;
    private static final int MAX_SAMPLES = 32;

    private final List<Segment> itinerary;
    private final List<LatLon> samples;

    GtfsLookupGeometry(List<Segment> itinerary) {
        this.itinerary = itinerary;
        samples = sample(itinerary);
    }

    record Segment(LatLon from, LatLon to) {
    }

    enum Evidence {
        UNKNOWN, DISTANT, NEARBY, MATCHES
    }

    Evidence compare(List<Segment> shape, List<LatLon> gtfsStops) {
        if (samples.isEmpty()) {
            return Evidence.UNKNOWN;
        }
        if (!shape.isEmpty()) {
            return comparePoints(samples, shape, 2);
        }
        return gtfsStops.size() < 3 ? Evidence.UNKNOWN
            : comparePoints(gtfsStops.stream().distinct().toList(), itinerary, 3);
    }

    static List<Segment> segments(List<LatLon> points) {
        List<Segment> result = new ArrayList<>();
        LatLon previous = null;
        for (LatLon point : points) {
            if (previous != null && point != null && !previous.equals(point)) {
                result.add(new Segment(previous, point));
            }
            previous = point;
        }
        return result;
    }

    private static Evidence comparePoints(List<LatLon> points, List<Segment> segments, int minNear) {
        if (points.size() < minNear) {
            return Evidence.UNKNOWN;
        }
        int close = 0;
        boolean inArea = false;
        LatLon firstClose = null;
        boolean span = false;
        for (LatLon point : points) {
            double distance = nearestDistance(point, segments);
            if (distance <= SAME_AREA_METRES) {
                inArea = true;
            }
            if (distance <= NEAR_METRES) {
                close++;
                if (firstClose == null) {
                    firstClose = point;
                } else if (firstClose.greatCircleDistance((ILatLon) point) >= MIN_ROUTE_METRES) {
                    span = true;
                }
            }
        }
        if (span && close >= minNear && 10 * close >= 7 * points.size()) {
            return Evidence.MATCHES;
        }
        return inArea ? Evidence.NEARBY : Evidence.DISTANT;
    }

    private static List<LatLon> sample(List<Segment> segments) {
        if (segments.isEmpty()) {
            return List.of();
        }
        double[] lengths = new double[segments.size()];
        double total = 0;
        for (int i = 0; i < lengths.length; i++) {
            Segment segment = segments.get(i);
            lengths[i] = segment.from().greatCircleDistance((ILatLon) segment.to());
            total += lengths[i];
        }
        if (!Double.isFinite(total) || total < MIN_ROUTE_METRES) {
            return List.of();
        }
        int sampleCount = Math.min(MAX_SAMPLES, 1 + (int) Math.ceil(total / NEAR_METRES));
        List<LatLon> points = new ArrayList<>(sampleCount);
        int index = 0;
        double travelled = 0;
        for (int i = 0; i < sampleCount; i++) {
            double target = total * i / (sampleCount - 1);
            while (index < segments.size() - 1 && travelled + lengths[index] < target) {
                travelled += lengths[index++];
            }
            Segment segment = segments.get(index);
            double fraction = lengths[index] == 0 ? 0 : (target - travelled) / lengths[index];
            double longitude = segment.from().lon() + lonDifference(segment.to().lon(), segment.from().lon()) * fraction;
            points.add(new LatLon(segment.from().lat() + (segment.to().lat() - segment.from().lat()) * fraction,
                lonDifference(longitude, 0)));
        }
        return points;
    }

    private static double nearestDistance(LatLon point, List<Segment> segments) {
        double minimum = Double.POSITIVE_INFINITY;
        double lonScale = METRES_PER_DEGREE * Math.cos(Math.toRadians(point.lat()));
        for (Segment segment : segments) {
            double ax = lonDifference(segment.from().lon(), point.lon()) * lonScale;
            double ay = (segment.from().lat() - point.lat()) * METRES_PER_DEGREE;
            double dx = lonDifference(segment.to().lon(), segment.from().lon()) * lonScale;
            double dy = (segment.to().lat() - segment.from().lat()) * METRES_PER_DEGREE;
            double squared = dx * dx + dy * dy;
            double t = squared == 0 ? 0 : Math.max(0, Math.min(1, -(ax * dx + ay * dy) / squared));
            minimum = Math.min(minimum, Math.hypot(ax + t * dx, ay + t * dy));
        }
        return minimum;
    }

    private static double lonDifference(double a, double b) {
        return Math.IEEEremainder(a - b, 360);
    }
}

