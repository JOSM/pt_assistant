package org.openstreetmap.josm.plugins.pt_assistant.utils;

import java.util.Collection;
import java.util.Comparator;
import java.util.Optional;

import org.openstreetmap.josm.data.coor.ILatLon;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.tools.Pair;


/**
 * Several utilities that help with calculating distances between points or line segments,
 * or have to do with relative orientation (e.g. to the right or left).
 *
 * At the moment the euclidean distance is used, but most of the time the great circle distance is probably best.
 */
public final class GeometryUtils {
    /** Approximate metres per degree of latitude on a spherical Earth. */
    public static final double METRES_PER_DEGREE_LAT = 111_320.0;

    private GeometryUtils() {
        // Private constructor to avoid instantiation
    }

    /** Returns latitude span in degrees corresponding to {@code metres}. */
    public static double latDeltaDegrees(double metres) {
        return metres / METRES_PER_DEGREE_LAT;
    }

    /** Returns longitude span in degrees corresponding to {@code metres} at {@code atLatDegrees}. */
    public static double lonDeltaDegrees(double metres, double atLatDegrees) {
        return metres / (METRES_PER_DEGREE_LAT * Math.max(0.01, Math.cos(Math.toRadians(atLatDegrees))));
    }

    /** Returns a bounding box padded by {@code radiusMetres} around {@code center}. */
    public static BBox bboxAround(ILatLon center, double radiusMetres) {
        double dLat = latDeltaDegrees(radiusMetres);
        double dLon = lonDeltaDegrees(radiusMetres, center.lat());
        return new BBox(center.lon() - dLon, center.lat() - dLat, center.lon() + dLon, center.lat() + dLat);
    }

    /** Returns an equirectangular {@code {east, north}} vector in metres from {@code a} to {@code b}. */
    public static double[] eastNorthMetres(ILatLon a, ILatLon b) {
        double y = (b.lat() - a.lat()) * METRES_PER_DEGREE_LAT;
        double x = (b.lon() - a.lon()) * METRES_PER_DEGREE_LAT * Math.cos(Math.toRadians((a.lat() + b.lat()) / 2.0));
        return new double[] {x, y};
    }

    /** Returns the coordinate of a node, or the bounding-box center of a way/relation, or {@code null} if unknown. */
    public static LatLon primitiveCenter(OsmPrimitive p) {
        if (p == null) {
            return null;
        }
        if (p instanceof Node n) {
            return n.isLatLonKnown() ? n.getCoor() : null;
        }
        BBox bbox = p.getBBox();
        return bbox != null && bbox.isValid() ? bbox.getCenter() : null;
    }

    /**
     * Direction of a point relative to a line
     *
     * @param line a pair of two points A and B, representing a line from A to B
     * @param point the point for which the direction relative to {@code line} is returned
     * @return a positive value when {@code point} is to the right of the line from A to B (looking in that direction).
     * A negative value when the point is to the left.
     * Otherwise 0 (also in cases where start and end of the line are identical and thus the direction can't be determined).
     */
    public static double direction(final Pair<ILatLon, ILatLon> line, final ILatLon point) {
        return (line.b.lon() - line.a.lon()) * (point.lat() - line.a.lat())
            - (line.b.lat() - line.a.lat()) * (point.lon() - line.a.lon());
    }

    public static double distance(final ILatLon point1, final ILatLon point2) {
        return Math.sqrt(distanceSquared(point1, point2));
    }

    public static double distanceSquared(final ILatLon point1, final ILatLon point2) {
        return Math.pow(point1.lon() - point2.lon(), 2) + Math.pow(point1.lat() - point2.lat(), 2);
    }

    public static <T extends ILatLon> double distPointToSegment(final Pair<T, T> lineSegment, final ILatLon point) {
        final double segmentLengthSquared = distanceSquared(lineSegment.a, lineSegment.b);
        if (segmentLengthSquared == 0) {
            return distance(point, lineSegment.a);
        }

        /*
         * A number between 0 and 1 corresponding to the point on the segment between the end points.
         * 0 means {@code lineSegment.a} is the point on the segment closest to {@code point},
         * 1 means {@code lineSegment.b} is the closest point. A value in between tells you where
         * on the segment the closest point is located.
         */
        final double nearestPositionOnSegment = Math.max(
            0,
            Math.min(
                1,
                (
                    (point.lon() - lineSegment.a.lon()) * (lineSegment.b.lon() - lineSegment.a.lon()) +
                    (point.lat() - lineSegment.a.lat()) * (lineSegment.b.lat() - lineSegment.a.lat())
                ) / segmentLengthSquared
            )
        );
        return distance(point, new LatLon(
            lineSegment.a.lat() + nearestPositionOnSegment * (lineSegment.b.lat() - lineSegment.a.lat()),
            lineSegment.a.lon() + nearestPositionOnSegment * (lineSegment.b.lon() - lineSegment.a.lon())
        ));
    }

    public static <T extends ILatLon> Optional<NearestSegment<T>> findNearestSegment(final Collection<Pair<T, T>> segments, final ILatLon point) {
        return segments.parallelStream().map(segment -> new NearestSegment<>(distPointToSegment(segment, point), segment)).min(Comparator.comparingDouble(segment -> segment.distance));
    }

    public static class NearestSegment<T extends ILatLon> {
        private final double distance;
        private final Pair<T, T> segment;

        public NearestSegment(final double distance, final Pair<T, T> segment) {
            this.distance = distance;
            this.segment = segment;
        }

        public double getDistance() {
            return distance;
        }

        public Pair<T, T> getSegment() {
            return segment;
        }
    }

    /**
     * Returns the distance from a point to a segment.
     *
     * @param p the point
     * @param a one end of the segment
     * @param b its other end
     * @return the distance in metres
     */
    public static double segmentMetres(LatLon p, LatLon a, LatLon b) {
        double scale = Math.cos(Math.toRadians(p.lat()));
        double dx = (b.lon() - a.lon()) * scale;
        double dy = b.lat() - a.lat();
        double lenSq = dx * dx + dy * dy;
        double t = lenSq == 0 ? 0
            : Math.max(0, Math.min(1, ((p.lon() - a.lon()) * scale * dx + (p.lat() - a.lat()) * dy) / lenSq));
        return p.greatCircleDistance(new LatLon(a.lat() + t * (b.lat() - a.lat()), a.lon() + t * (b.lon() - a.lon())));
    }
}
