// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.io.IllegalDataException;
import org.openstreetmap.josm.plugins.pt_assistant.utils.OverpassServer;
import org.openstreetmap.josm.tools.Logging;

/**
 * Downloads all OSM {@code stop_position} nodes and {@code platform} nodes/ways within a bounding box from Overpass
 * in one query and stores them in {@link OsmCacheDb}. Always invoke only after explicit user permission.
 */
public final class OsmStopBboxFetcher {

    /** Server-side time limit of the query in seconds; stops of a whole region take well under a minute. */
    static final int QUERY_TIMEOUT_SECONDS = 300;

    /** Result of a bbox stop download. */
    public record FetchResult(int stopsIngested, int ghostsRemoved, boolean complete, boolean cancelled,
        String error) {
    }

    private OsmStopBboxFetcher() {
    }

    /**
     * Builds an Overpass QL query fetching all {@code stop_position} nodes and {@code platform} nodes/ways
     * (including {@code highway=bus_stop|platform}, {@code railway=tram_stop|platform|halt|stop}, and
     * lifecycle-prefixed stops) plus the nodes of platform ways so geometry and {@code osm_way_node} are complete.
     * The box is rounded outwards to the 6 decimals of the query, so that it covers all of {@code bbox}. It goes for
     * the stops only: a global {@code [bbox]} would drop the nodes outside it of a platform way on its edge.
     */
    public static String buildStopsBboxQuery(OsmCacheDb.BBox bbox) {
        return String.format(Locale.ROOT, """
            [out:xml][timeout:%d];
            (
            %s)->.stops;
            (.stops; node(w.stops););
            out meta qt;
            """,
            QUERY_TIMEOUT_SECONDS, stopSelectors(String.format(Locale.ROOT, "(%.6f,%.6f,%.6f,%.6f)",
                down(bbox.minLat()), down(bbox.minLon()), up(bbox.maxLat()), up(bbox.maxLon()))));
    }

    /**
     * Returns the Overpass QL statements that select all stops.
     *
     * @param box the box of each statement, {@code (south,west,north,east)}
     * @return the statements, one per line
     */
    static String stopSelectors(String box) {
        StringBuilder q = new StringBuilder("""
              node["public_transport"="stop_position"]%1$s;
              nw["public_transport"="platform"]%1$s;
              nw["highway"="bus_stop"]%1$s;
              nw["highway"="platform"]%1$s;
              nw["railway"~"^(tram_stop|platform|halt|stop)$"]%1$s;
            """.replace("%1$s", box));
        // each key by itself: the server looks those up, but goes through all keys for a pattern
        for (String prefix : List.of("disused", "abandoned", "was", "razed", "removed")) {
            for (String key : List.of("public_transport", "highway", "railway")) {
                q.append("  nw[\"").append(prefix).append(':').append(key).append("\"]").append(box).append(";\n");
            }
        }
        return q.toString();
    }

    private static double down(double deg) {
        return BigDecimal.valueOf(deg).setScale(6, RoundingMode.FLOOR).doubleValue();
    }

    private static double up(double deg) {
        return BigDecimal.valueOf(deg).setScale(6, RoundingMode.CEILING).doubleValue();
    }

    /** Estimates the surface area of {@code bbox} in square kilometres. */
    public static double estimateAreaKm2(OsmCacheDb.BBox bbox) {
        if (bbox == null) {
            return 0.0;
        }
        double midLatRad = Math.toRadians((bbox.minLat() + bbox.maxLat()) / 2.0);
        double heightKm = Math.max(0.0, bbox.maxLat() - bbox.minLat()) * 111.32;
        double widthKm = Math.max(0.0, bbox.maxLon() - bbox.minLon()) * 111.32 * Math.max(0.01, Math.cos(midLatRad));
        return heightKm * widthKm;
    }

    /**
     * Blocking; run on the cache background thread. Downloads all stops in {@code bbox} from Overpass, ingests them
     * into {@link OsmCacheDb}, reconciles removed stops inside {@code bbox}, and records the snapshot timestamp.
     */
    public static FetchResult downloadAndCache(OsmCacheDb.BBox bbox, AtomicBoolean cancelled,
        Consumer<String> progress) throws SQLException {
        if (cancelled != null && cancelled.get()) {
            return new FetchResult(0, 0, false, true, null);
        }
        report(tr("Downloading stops from Overpass ({0})…", OverpassServer.name()), progress);
        String query = buildStopsBboxQuery(bbox);
        Logging.debug(query);
        Set<OsmCacheDb.ObjRef> presentStops = new LinkedHashSet<>();
        int ingestedStops;
        // what the cache stores from here on (an upload, say) may be missing from the answer without being gone
        Instant storedBefore = Instant.now().minus(OsmCacheDb.OVERPASS_LAG);
        try {
            OsmCacheUpdater.OverpassResult result = OsmCacheUpdater.runOverpass(query);
            DataSet ds = result.dataSet();
            // what did arrive is current, even if the answer is incomplete
            ingestedStops = OsmCacheDb.ingest(ds.allPrimitives()).stops();
            if (result.error() != null) {
                return failed(result.error(), ingestedStops, progress);
            }
            for (OsmPrimitive p : ds.allNonDeletedPrimitives()) {
                if (OsmCacheDb.isStop(p) && !p.isNew()) {
                    presentStops.add(new OsmCacheDb.ObjRef(OsmCacheDb.typeCode(p), p.getUniqueId()));
                }
            }
        } catch (IOException | IllegalDataException e) {
            Logging.warn(e);
            return failed(e.getMessage(), 0, progress);
        }

        int ghostsRemoved = OsmCacheDb.reconcileStopsInBbox(bbox, presentStops, storedBefore);
        OsmCacheDb.recordStopBboxFetch(bbox, presentStops.size());
        String doneMsg = trn("OSM cache: downloaded {0} stop for the bbox.",
            "OSM cache: downloaded {0} stops for the bbox.", presentStops.size(), presentStops.size());
        if (ghostsRemoved > 0) {
            doneMsg += " " + trn("{0} stop that is gone from OSM was removed from the cache.",
                "{0} stops that are gone from OSM were removed from the cache.", ghostsRemoved, ghostsRemoved);
        }
        report(doneMsg, progress);
        return new FetchResult(ingestedStops, ghostsRemoved, true, false, null);
    }

    /** Runs a query; replaced in tests. */
    @FunctionalInterface
    interface Runner {
        OsmCacheUpdater.OverpassResult run(String query) throws IOException, IllegalDataException;
    }

    /**
     * Blocking; run on the cache background thread. Downloads the stops of a small area, to get an idea of how they
     * are tagged. If that fails, Overpass still counts as usable for the rest of the session.
     *
     * @param bbox the area
     * @return whether it is worth to ask again later: the server was busy
     * @throws SQLException if the cache cannot be written
     */
    public static boolean downloadSample(OsmCacheDb.BBox bbox) throws SQLException {
        return downloadSample(bbox, OsmCacheUpdater::runOverpassNow);
    }

    static boolean downloadSample(OsmCacheDb.BBox bbox, Runner overpass) throws SQLException {
        try {
            OsmCacheUpdater.OverpassResult result = overpass.run(buildStopsBboxQuery(bbox));
            int stops = OsmCacheDb.ingest(result.dataSet().allPrimitives()).stops();
            if (result.error() == null) {
                OsmCacheDb.recordStopBboxFetch(bbox, stops);
            }
            return false;
        } catch (OsmCacheUpdater.HttpStatusException e) {
            Logging.debug(e);
            return e.isServerBusy();
        } catch (IOException | IllegalDataException e) {
            Logging.debug(e);
            return false;
        }
    }

    private static FetchResult failed(String error, int ingestedStops, Consumer<String> progress) {
        report(tr("OSM cache: stop download incomplete ({0}).", error), progress);
        return new FetchResult(ingestedStops, 0, false, false, error);
    }

    private static void report(String msg, Consumer<String> progress) {
        OsmCacheStatus.set(msg);
        if (progress != null) {
            progress.accept(msg);
        }
    }
}
