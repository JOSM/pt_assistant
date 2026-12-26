// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.tools.Logging;

/**
 * Downloads the current ways near stops, to find the way a route serves a stop on when that way is not loaded.
 * Asks Overpass for the ways within {@link #RADIUS_METRES} of each stop (exact geometry); if Overpass fails, falls
 * back to the OSM API's map call for a small box around each stop, which only returns ways with a node in the box,
 * hence the larger {@link #API_BOX_METRES}.
 */
public final class StopWayFetcher {

    /** How far from a stop its way may lie. */
    public static final double RADIUS_METRES = 10;
    /** Half the side of the box asked from the OSM API when Overpass fails. */
    static final double API_BOX_METRES = 40;

    private StopWayFetcher() {
    }

    /** Returns the ways near the points (with their nodes), downloaded now; never null. */
    public static DataSet fetch(List<LatLon> points, String routeMode) throws IOException {
        return fetch(points, routeMode, RADIUS_METRES);
    }

    /**
     * Downloads the ways near the points, with their nodes.
     *
     * @param points the points
     * @param routeMode the value of the {@code route} tag, which says what ways are suitable
     * @param metres how far from the points the ways may be
     * @return the ways; never null
     * @throws IOException if they cannot be downloaded
     */
    public static DataSet fetch(List<LatLon> points, String routeMode, double metres) throws IOException {
        DataSet ds = new DataSet();
        if (points.isEmpty()) {
            return ds;
        }
        try {
            OsmCacheUpdater.OverpassResult result = OsmCacheUpdater.runOverpass(buildQuery(points, routeMode, metres));
            if (result.error() == null) {
                return result.dataSet();
            }
            Logging.warn("Overpass: " + result.error());
        } catch (IOException | org.openstreetmap.josm.io.IllegalDataException e) {
            Logging.warn("Overpass failed, asking the OSM API: " + e.getMessage());
        }
        try {
            // stops close together share one area
            for (OsmCacheDb.BBox area : OsmApiFallback.clusterBoxes(
                    points.stream().map(p -> new double[] {p.lat(), p.lon()}).toList(),
                    Math.max(API_BOX_METRES, metres), OsmApiFallback.MAX_SPAN_DEG)) {
                OsmApiFallback.download(area, ds);
            }
        } catch (org.openstreetmap.josm.io.OsmTransferException e) {
            throw new IOException(e.getMessage(), e);
        }
        return ds;
    }

    static String buildQuery(List<LatLon> points, String routeMode) {
        return buildQuery(points, routeMode, RADIUS_METRES);
    }

    private static String buildQuery(List<LatLon> points, String routeMode, double metres) {
        StringBuilder q = new StringBuilder("[out:xml][timeout:60];\n(\n");
        List<String> filters = StopWayFinder.overpassWayFilters(routeMode);
        for (LatLon p : points) {
            String around = String.format(Locale.ROOT, "(around:%.0f,%.7f,%.7f)", metres, p.lat(), p.lon());
            for (String f : filters) {
                q.append("  way").append(around).append(f).append(";\n");
            }
        }
        q.append(");\n(._;>;);\nout meta;\n");
        return q.toString();
    }

    static OsmCacheDb.BBox box(LatLon p, double halfMetres) {
        double dLat = org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils.latDeltaDegrees(halfMetres);
        double dLon = org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils.lonDeltaDegrees(halfMetres, p.lat());
        return new OsmCacheDb.BBox(p.lat() - dLat, p.lon() - dLon, p.lat() + dLat, p.lon() + dLon);
    }
}
