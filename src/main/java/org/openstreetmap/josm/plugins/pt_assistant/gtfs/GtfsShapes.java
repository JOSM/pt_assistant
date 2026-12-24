// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsShapePoint;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;

/**
 * Tells the shapes that follow the road from those that only connect the stops, and finds the shape of a variant
 * in a feed that does not say which one it is.
 */
final class GtfsShapes {

    /** A shape passes a stop, and starts or ends at one, if it comes this close to it. */
    static final double STOP_DISTANCE_METRES = 60;
    /** A corner this close to a stop is at that stop. */
    private static final double AT_STOP_METRES = 5;
    /** Points this close to a straight line are on it. */
    private static final double STRAIGHT_METRES = 3;
    /** Few roads go straight on for longer than this. */
    private static final double LONG_PIECE_METRES = 500;
    /** Shapes that stay this close to each other are the same road. */
    private static final double SAME_ROAD_METRES = 25;
    private static final double METRES_PER_DEGREE = 111_195;

    private GtfsShapes() {
    }

    /**
     * A shape that may be the one of a variant.
     *
     * @param shapeId its id in the feed
     * @param points its points
     * @param stopDistance how far it stays from the stop it misses most, in metres
     */
    record Candidate(String shapeId, List<GtfsShapePoint> points, double stopDistance) {
    }

    /** The positions of the stops of a feed. */
    static final class StopIndex {
        private static final double CELL_DEGREES = 0.001;
        private final Map<Long, List<double[]>> cells = new HashMap<>();

        void add(double lat, double lon) {
            cells.computeIfAbsent(key(cell(lat), cell(lon)), k -> new ArrayList<>(2)).add(new double[] {lat, lon});
        }

        boolean hasStopAt(GtfsShapePoint point) {
            double cos = Math.cos(Math.toRadians(point.getLat()));
            for (long y = cell(point.getLat()) - 1; y <= cell(point.getLat()) + 1; y++) {
                for (long x = cell(point.getLon()) - 1; x <= cell(point.getLon()) + 1; x++) {
                    for (double[] stop : cells.getOrDefault(key(y, x), List.of())) {
                        if (Math.hypot((stop[0] - point.getLat()) * METRES_PER_DEGREE,
                            (stop[1] - point.getLon()) * METRES_PER_DEGREE * cos) <= AT_STOP_METRES) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }

        private static long cell(double degrees) {
            return (long) Math.floor(degrees / CELL_DEGREES);
        }

        private static long key(long y, long x) {
            return y * 1_000_000 + x;
        }
    }

    /** Returns whether the shape has no corner except at stops: straight lines, that say nothing about the road. */
    static boolean onlyConnectsStops(List<GtfsShapePoint> shape, StopIndex stops) {
        double[][] line = project(shape, shape);
        boolean[] corners = new boolean[line.length];
        if (line.length > 0) {
            corners[0] = true;
            corners[line.length - 1] = true;
            markCorners(line, corners);
        }
        for (int i = 0; i < line.length; i++) {
            if (corners[i] && !stops.hasStopAt(shape.get(i))) {
                return false;
            }
        }
        return true;
    }

    /** Marks the points that are not on a straight line between those marked around them (Douglas-Peucker). */
    private static void markCorners(double[][] line, boolean[] corners) {
        List<int[]> open = new ArrayList<>();
        open.add(new int[] {0, line.length - 1});
        while (!open.isEmpty()) {
            int[] part = open.remove(open.size() - 1);
            int corner = -1;
            double farthest = STRAIGHT_METRES;
            for (int i = part[0] + 1; i < part[1]; i++) {
                double distance = distance(line[i], line[part[0]], line[part[1]]);
                if (distance > farthest) {
                    farthest = distance;
                    corner = i;
                }
            }
            if (corner >= 0) {
                corners[corner] = true;
                open.add(new int[] {part[0], corner});
                open.add(new int[] {corner, part[1]});
            }
        }
    }

    /** Returns whether most of the shape is in pieces short enough for a road. */
    static boolean followsRoad(List<GtfsShapePoint> shape) {
        double[][] line = project(shape, shape);
        double total = 0;
        double inLongPieces = 0;
        for (int i = 1; i < line.length; i++) {
            double length = Math.hypot(line[i][0] - line[i - 1][0], line[i][1] - line[i - 1][1]);
            total += length;
            if (length > LONG_PIECE_METRES) {
                inLongPieces += length;
            }
        }
        return total > 0 && inLongPieces < total / 2;
    }

    /**
     * Returns the shapes that start and end at the termini and pass all stops in their order, the closest first.
     * Of shapes along the same road only the closest is returned.
     */
    static List<Candidate> candidates(List<GtfsStop> stops, Map<String, List<GtfsShapePoint>> shapes) {
        List<Candidate> fitting = new ArrayList<>();
        for (Map.Entry<String, List<GtfsShapePoint>> shape : shapes.entrySet()) {
            List<GtfsShapePoint> points = shape.getValue();
            if (points.size() < 2 || stops.size() < 2 || !startsAndEndsAt(stops, points.get(0), points.get(points.size() - 1))
                || !followsRoad(points)) {
                continue;
            }
            double distance = stopDistance(stops, points);
            if (distance <= STOP_DISTANCE_METRES) {
                fitting.add(new Candidate(shape.getKey(), points, distance));
            }
        }
        fitting.sort(Comparator.comparingDouble(Candidate::stopDistance).thenComparing(Candidate::shapeId));
        List<Candidate> different = new ArrayList<>();
        for (Candidate candidate : fitting) {
            if (different.stream().noneMatch(other -> sameRoad(other.points(), candidate.points()))) {
                different.add(candidate);
            }
        }
        return different;
    }

    static boolean startsAndEndsAt(List<GtfsStop> stops, GtfsShapePoint first, GtfsShapePoint last) {
        return metres(stops.get(0), first) <= STOP_DISTANCE_METRES
            && metres(stops.get(stops.size() - 1), last) <= STOP_DISTANCE_METRES;
    }

    private static double metres(GtfsStop stop, GtfsShapePoint point) {
        return Math.hypot((stop.getLat() - point.getLat()) * METRES_PER_DEGREE,
            (stop.getLon() - point.getLon()) * METRES_PER_DEGREE * Math.cos(Math.toRadians(point.getLat())));
    }

    /** Returns how far the shape stays from the stop it misses most, if it passes the stops in their order. */
    private static double stopDistance(List<GtfsStop> stops, List<GtfsShapePoint> shape) {
        double[][] line = project(shape, shape);
        double[][] positions = project(stops.stream()
            .map(stop -> new GtfsShapePoint(stop.getLat(), stop.getLon(), 0)).toList(), shape);
        // per piece of the shape: the greatest distance so far, if the last stop was passed there or before
        double[] worst = new double[line.length - 1];
        for (double[] position : positions) {
            double before = Double.POSITIVE_INFINITY;
            for (int i = 0; i < worst.length; i++) {
                before = Math.min(before, worst[i]);
                worst[i] = Math.max(before, distance(position, line[i], line[i + 1]));
            }
        }
        return Arrays.stream(worst).min().orElse(Double.POSITIVE_INFINITY);
    }

    private static boolean sameRoad(List<GtfsShapePoint> a, List<GtfsShapePoint> b) {
        double[][] first = project(a, a);
        double[][] second = project(b, a);
        return staysAlong(first, second) && staysAlong(second, first);
    }

    private static boolean staysAlong(double[][] points, double[][] line) {
        for (double[] point : points) {
            boolean near = false;
            for (int i = 1; i < line.length && !near; i++) {
                near = distance(point, line[i - 1], line[i]) <= SAME_ROAD_METRES;
            }
            if (!near) {
                return false;
            }
        }
        return true;
    }

    /** Returns the points in metres, on a plane that fits the area of {@code reference}. */
    private static double[][] project(Collection<GtfsShapePoint> points, List<GtfsShapePoint> reference) {
        double cos = reference.isEmpty() ? 1 : Math.cos(Math.toRadians(reference.get(0).getLat()));
        return points.stream().map(point -> new double[] {point.getLon() * METRES_PER_DEGREE * cos,
            point.getLat() * METRES_PER_DEGREE}).toArray(double[][]::new);
    }

    private static double distance(double[] point, double[] from, double[] to) {
        double dx = to[0] - from[0];
        double dy = to[1] - from[1];
        double square = dx * dx + dy * dy;
        double along = square == 0 ? 0
            : Math.max(0, Math.min(1, ((point[0] - from[0]) * dx + (point[1] - from[1]) * dy) / square));
        return Math.hypot(point[0] - from[0] - along * dx, point[1] - from[1] - along * dy);
    }
}
