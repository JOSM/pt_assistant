// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import java.io.IOException;
import java.net.ConnectException;
import java.util.List;
import java.util.Locale;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Tagged;
import org.openstreetmap.josm.io.IllegalDataException;
import org.openstreetmap.josm.plugins.pt_assistant.utils.OverpassStatus;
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

    /** Keys of objects that a stop can be called after. A building comes last: the others say more. */
    private static final List<String> PLACE_KEYS = List.of("amenity", "healthcare", "tourism", "historic", "leisure",
        "office", "shop", "craft", "man_made", "building");

    private static final int BUSY_ATTEMPTS = 5;
    private static final int CONNECT_ATTEMPTS = 3;
    private static final long BUSY_PAUSE_MS = 10_000;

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
        return fetch(points, metres, buildQuery(points, routeMode, metres), OsmCacheUpdater::runOverpass);
    }

    /**
     * Downloads what has a name near the points: streets, and what a stop can be called after. This can be asked for
     * many points in a row, so if Overpass is only busy it waits and asks again, up to a few minutes. Call it in the
     * background.
     *
     * @param points the points
     * @param metres how far from the points it may be
     * @return the objects; never null
     * @throws IOException if they cannot be downloaded
     */
    public static DataSet fetchNamed(List<LatLon> points, double metres) throws IOException {
        return fetch(points, metres, buildNamedQuery(points, metres), StopWayFetcher::askPatiently);
    }

    private static OsmCacheUpdater.OverpassResult askPatiently(String query) throws IOException, IllegalDataException {
        if (!OverpassStatus.usable()) {
            // says why
            return OsmCacheUpdater.runOverpass(query);
        }
        try {
            return askPatiently(query, OsmCacheUpdater::runOverpassNow, BUSY_PAUSE_MS);
        } catch (BusyException e) {
            throw e;
        } catch (IOException e) {
            OverpassStatus.failed(e.getMessage());
            throw e;
        }
    }

    /** Sends a query to Overpass. */
    @FunctionalInterface
    interface Source {
        OsmCacheUpdater.OverpassResult get(String query) throws IOException, IllegalDataException;
    }

    /** Overpass stays busy: neither a reason to ask the OSM API for so much, nor to stop using Overpass. */
    static final class BusyException extends IOException {
        private static final long serialVersionUID = 1L;

        BusyException(IOException cause) {
            super(cause.getMessage(), cause);
        }
    }

    static OsmCacheUpdater.OverpassResult askPatiently(String query, Source source, long pauseMs)
        throws IOException, IllegalDataException {
        for (int attempt = 1; ; attempt++) {
            try {
                return source.get(query);
            } catch (OsmCacheUpdater.HttpStatusException e) {
                if (!e.isServerBusy()) {
                    throw e;
                }
                if (attempt >= BUSY_ATTEMPTS) {
                    throw new BusyException(e);
                }
                Logging.info("Overpass is busy, asking again: " + e.getMessage());
            } catch (ConnectException e) {
                // it refuses connections for a moment too, but it can also be down
                if (attempt >= CONNECT_ATTEMPTS) {
                    throw e;
                }
                Logging.info("No connection to Overpass, trying again: " + e.getMessage());
            }
            try {
                Thread.sleep(pauseMs * attempt);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
        }
    }

    private static DataSet fetch(List<LatLon> points, double metres, String query, Source source) throws IOException {
        DataSet ds = new DataSet();
        if (points.isEmpty()) {
            return ds;
        }
        try {
            OsmCacheUpdater.OverpassResult result = source.get(query);
            if (result.error() == null) {
                return result.dataSet();
            }
            Logging.warn("Overpass: " + result.error());
        } catch (BusyException e) {
            throw e;
        } catch (IOException | IllegalDataException e) {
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

    static String buildNamedQuery(List<LatLon> points, double metres) {
        StringBuilder q = new StringBuilder("[out:xml][timeout:90];\n(\n");
        String keys = String.join("|", PLACE_KEYS);
        for (LatLon p : points) {
            String around = String.format(Locale.ROOT, "(around:%.0f,%.7f,%.7f)", metres, p.lat(), p.lon());
            q.append("  way").append(around).append("[highway][name];\n");
            q.append("  nwr").append(around).append("[name][~\"^(").append(keys).append(")$\"~\".\"];\n");
            q.append("  nwr").append(around).append("[name][railway~\"^(station|halt)$\"];\n");
            q.append("  nwr").append(around).append("[name][landuse=cemetery];\n");
            // the area of a whole town is not needed
            q.append("  node").append(around).append("[name][place];\n");
        }
        q.append(");\n(._;>;);\nout meta;\n");
        return q.toString();
    }

    /**
     * Returns the tag that makes something with a name an object that a stop can be called after.
     *
     * @param p the object
     * @return the tag, as {@code amenity=place_of_worship}; null if it is something else
     */
    public static String placeTag(Tagged p) {
        for (String key : PLACE_KEYS) {
            if (p.hasKey(key) && !p.hasTag(key, "no")) {
                return key + "=" + p.get(key);
            }
        }
        if (p.hasTag("railway", "station", "halt")) {
            return "railway=" + p.get("railway");
        }
        if (p.hasTag("landuse", "cemetery")) {
            return "landuse=cemetery";
        }
        return p.hasKey("place") ? "place=" + p.get("place") : null;
    }

    static OsmCacheDb.BBox box(LatLon p, double halfMetres) {
        double dLat = org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils.latDeltaDegrees(halfMetres);
        double dLon = org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils.lonDeltaDegrees(halfMetres, p.lat());
        return new OsmCacheDb.BBox(p.lat() - dLat, p.lon() - dLon, p.lat() + dLat, p.lon() + dLon);
    }
}
