// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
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
 * and stores them in {@link OsmCacheDb}. Always invoke only after explicit user permission.
 */
public final class OsmStopBboxFetcher {

    /** Maximum latitude or longitude span per Overpass tile before splitting into a grid. */
    static final double MAX_TILE_SPAN_DEG = 0.5;

    /** Result of a bbox stop download. */
    public record FetchResult(int tilesTotal, int tilesCompleted, int stopsIngested, int ghostsRemoved,
        boolean complete, boolean cancelled, String error) {
    }

    private OsmStopBboxFetcher() {
    }

    /**
     * Builds an Overpass QL query fetching all {@code stop_position} nodes and {@code platform} nodes/ways
     * (including {@code highway=bus_stop|platform}, {@code railway=tram_stop|platform|halt|stop}, and
     * lifecycle-prefixed stops) plus the nodes of platform ways so geometry and {@code osm_way_node} are complete.
     */
    public static String buildStopsBboxQuery(OsmCacheDb.BBox bbox) {
        return String.format(Locale.ROOT,
            "[out:xml][timeout:180][bbox:%.6f,%.6f,%.6f,%.6f];\n"
                + "(\n"
                + "  node[\"public_transport\"=\"stop_position\"];\n"
                + "  nw[\"public_transport\"=\"platform\"];\n"
                + "  nw[\"highway\"=\"bus_stop\"];\n"
                + "  nw[\"highway\"=\"platform\"];\n"
                + "  nw[\"railway\"~\"^(tram_stop|platform|halt|stop)$\"];\n"
                + "  nw[~\"^(disused|abandoned|was|razed|removed):(public_transport|highway|railway)$\"~\".\"];\n"
                + ")->.stops;\n"
                + "(.stops; node(w.stops););\n"
                + "out meta qt;\n",
            bbox.minLat(), bbox.minLon(), bbox.maxLat(), bbox.maxLon());
    }

    /** Splits {@code bbox} into a grid of tiles whose lat/lon spans do not exceed {@code maxSpanDeg}. */
    public static List<OsmCacheDb.BBox> splitTiles(OsmCacheDb.BBox bbox, double maxSpanDeg) {
        double latSpan = Math.max(0.0, bbox.maxLat() - bbox.minLat());
        double lonSpan = Math.max(0.0, bbox.maxLon() - bbox.minLon());
        int rows = Math.max(1, (int) Math.ceil(latSpan / maxSpanDeg));
        int cols = Math.max(1, (int) Math.ceil(lonSpan / maxSpanDeg));
        if (rows == 1 && cols == 1) {
            return List.of(bbox);
        }
        List<OsmCacheDb.BBox> tiles = new ArrayList<>(rows * cols);
        double dLat = latSpan / rows;
        double dLon = lonSpan / cols;
        for (int r = 0; r < rows; r++) {
            double s = bbox.minLat() + r * dLat;
            double n = (r == rows - 1) ? bbox.maxLat() : bbox.minLat() + (r + 1) * dLat;
            for (int c = 0; c < cols; c++) {
                double w = bbox.minLon() + c * dLon;
                double e = (c == cols - 1) ? bbox.maxLon() : bbox.minLon() + (c + 1) * dLon;
                tiles.add(new OsmCacheDb.BBox(s, w, n, e));
            }
        }
        return tiles;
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
     * Blocking; run on the cache background thread. Downloads all stops in {@code bbox} from Overpass (tiling if
     * needed), ingests them into {@link OsmCacheDb}, reconciles removed stops inside {@code bbox}, and records the
     * snapshot timestamp.
     */
    public static FetchResult downloadAndCache(OsmCacheDb.BBox bbox, AtomicBoolean cancelled,
        Consumer<String> progress) throws SQLException {
        List<OsmCacheDb.BBox> tiles = splitTiles(bbox, MAX_TILE_SPAN_DEG);
        Set<OsmCacheDb.ObjRef> presentStops = new LinkedHashSet<>();
        int totalIngested = 0;
        int completed = 0;
        String error = null;

        for (int i = 0; i < tiles.size(); i++) {
            if (cancelled != null && cancelled.get()) {
                return new FetchResult(tiles.size(), completed, totalIngested, 0, false, true, null);
            }
            OsmCacheDb.BBox tile = tiles.get(i);
            String msg = tiles.size() == 1
                ? tr("Downloading stops from Overpass ({0})…", OverpassServer.name())
                : tr("Downloading stops from Overpass ({0}) — tile {1}/{2}…",
                    OverpassServer.name(), i + 1, tiles.size());
            OsmCacheStatus.set(msg);
            if (progress != null) {
                progress.accept(msg);
            }
            String query = buildStopsBboxQuery(tile);
            Logging.debug(query);
            try {
                OsmCacheUpdater.OverpassResult result = OsmCacheUpdater.runOverpass(query);
                DataSet ds = result.dataSet();
                OsmCacheDb.IngestResult ingested = OsmCacheDb.ingest(ds.allPrimitives());
                totalIngested += ingested.stops();
                for (OsmPrimitive p : ds.allNonDeletedPrimitives()) {
                    if (OsmCacheDb.isStop(p) && !p.isNew()) {
                        presentStops.add(new OsmCacheDb.ObjRef(OsmCacheDb.typeCode(p), p.getUniqueId()));
                    }
                }
                if (result.error() != null) {
                    error = result.error();
                    break;
                }
                completed++;
            } catch (IOException | IllegalDataException e) {
                Logging.warn(e);
                error = e.getMessage();
                break;
            }
        }

        boolean complete = error == null && completed == tiles.size();
        int ghostsRemoved = 0;
        if (complete) {
            ghostsRemoved = OsmCacheDb.reconcileStopsInBbox(bbox, presentStops);
            OsmCacheDb.recordStopBboxFetch(bbox, presentStops.size());
            String doneMsg = trn("OSM cache: downloaded {0} stop for bbox ({1} removed).",
                "OSM cache: downloaded {0} stops for bbox ({1} removed).",
                presentStops.size(), presentStops.size(), ghostsRemoved);
            OsmCacheStatus.set(doneMsg);
            if (progress != null) {
                progress.accept(doneMsg);
            }
        } else if (error != null) {
            String errMsg = tr("OSM cache: stop download incomplete ({0}).", error);
            OsmCacheStatus.set(errMsg);
            if (progress != null) {
                progress.accept(errMsg);
            }
        }
        return new FetchResult(tiles.size(), completed, totalIngested, ghostsRemoved, complete, false, error);
    }
}
