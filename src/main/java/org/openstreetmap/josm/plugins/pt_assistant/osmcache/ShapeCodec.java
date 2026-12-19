// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import java.util.ArrayList;
import java.util.List;

import org.openstreetmap.josm.data.coor.LatLon;

/**
 * Approximate route shapes for the cache: simplified to {@link #TOLERANCE_M} and stored as an encoded polyline
 * (the common "Google" format, 5 decimals, about 1 m).
 */
final class ShapeCodec {

    /** Points closer than this to the simplified line are dropped. */
    static final double TOLERANCE_M = 10;

    private static final double EARTH_M = 6_371_008.8;

    private ShapeCodec() {
    }

    /** Returns the line simplified with Douglas-Peucker, keeping its first and last point. */
    static List<LatLon> simplify(List<LatLon> points, double toleranceMetres) {
        if (points.size() < 3) {
            return new ArrayList<>(points);
        }
        // local flat projection, good enough for a route
        double lat0 = Math.toRadians(points.get(0).lat());
        double kx = Math.cos(lat0) * Math.PI / 180 * EARTH_M;
        double ky = Math.PI / 180 * EARTH_M;
        int n = points.size();
        double[] x = new double[n];
        double[] y = new double[n];
        for (int i = 0; i < n; i++) {
            x[i] = points.get(i).lon() * kx;
            y[i] = points.get(i).lat() * ky;
        }
        boolean[] keep = new boolean[n];
        keep[0] = true;
        keep[n - 1] = true;
        // iterative, so long routes cannot overflow the stack
        List<int[]> stack = new ArrayList<>();
        stack.add(new int[] {0, n - 1});
        while (!stack.isEmpty()) {
            int[] seg = stack.remove(stack.size() - 1);
            int a = seg[0];
            int b = seg[1];
            double max = -1;
            int idx = -1;
            for (int i = a + 1; i < b; i++) {
                double d = segmentDistance(x[i], y[i], x[a], y[a], x[b], y[b]);
                if (d > max) {
                    max = d;
                    idx = i;
                }
            }
            if (idx >= 0 && max > toleranceMetres) {
                keep[idx] = true;
                stack.add(new int[] {a, idx});
                stack.add(new int[] {idx, b});
            }
        }
        List<LatLon> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (keep[i]) {
                out.add(points.get(i));
            }
        }
        return out;
    }

    private static double segmentDistance(double px, double py, double ax, double ay, double bx, double by) {
        double dx = bx - ax;
        double dy = by - ay;
        double len2 = dx * dx + dy * dy;
        double t = len2 == 0 ? 0 : Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / len2));
        double ex = ax + t * dx - px;
        double ey = ay + t * dy - py;
        return Math.sqrt(ex * ex + ey * ey);
    }

    /** Returns the length of the line in metres. */
    static double lengthMetres(List<LatLon> points) {
        double sum = 0;
        for (int i = 1; i < points.size(); i++) {
            sum += points.get(i - 1).greatCircleDistance(points.get(i));
        }
        return sum;
    }

    static String encode(List<LatLon> points) {
        StringBuilder sb = new StringBuilder();
        long prevLat = 0;
        long prevLon = 0;
        for (LatLon p : points) {
            long lat = Math.round(p.lat() * 1e5);
            long lon = Math.round(p.lon() * 1e5);
            encodeValue(sb, lat - prevLat);
            encodeValue(sb, lon - prevLon);
            prevLat = lat;
            prevLon = lon;
        }
        return sb.toString();
    }

    private static void encodeValue(StringBuilder sb, long value) {
        long v = value < 0 ? ~(value << 1) : value << 1;
        while (v >= 0x20) {
            sb.append((char) ((0x20 | (v & 0x1f)) + 63));
            v >>= 5;
        }
        sb.append((char) (v + 63));
    }

    static List<LatLon> decode(String encoded) {
        List<LatLon> out = new ArrayList<>();
        int i = 0;
        long lat = 0;
        long lon = 0;
        while (i < encoded.length()) {
            long[] r = decodeValue(encoded, i);
            lat += r[0];
            r = decodeValue(encoded, (int) r[1]);
            lon += r[0];
            i = (int) r[1];
            out.add(new LatLon(lat / 1e5, lon / 1e5));
        }
        return out;
    }

    /** Returns {value, next index}. */
    private static long[] decodeValue(String s, int start) {
        long result = 0;
        int shift = 0;
        int i = start;
        int b;
        do {
            b = s.charAt(i++) - 63;
            result |= (long) (b & 0x1f) << shift;
            shift += 5;
        } while (b >= 0x20);
        return new long[] {(result & 1) != 0 ? ~(result >> 1) : result >> 1, i};
    }
}
