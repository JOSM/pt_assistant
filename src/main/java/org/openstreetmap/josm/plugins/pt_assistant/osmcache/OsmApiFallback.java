// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.DataSetMerger;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.SimplePrimitiveId;
import org.openstreetmap.josm.gui.progress.NullProgressMonitor;
import org.openstreetmap.josm.io.BoundingBoxDownloader;
import org.openstreetmap.josm.io.MultiFetchServerObjectReader;
import org.openstreetmap.josm.io.OsmApiException;
import org.openstreetmap.josm.io.OsmServerBackreferenceReader;
import org.openstreetmap.josm.io.OsmTransferException;
import org.openstreetmap.josm.tools.Logging;

/**
 * Gets OSM data from the main OSM API when Overpass is not available: small areas around the GTFS stops (the API
 * cannot search by tag), and objects by id. Areas that the API refuses as too big are split.
 */
final class OsmApiFallback {

    /**
     * Areas around stops that overlap are joined into one request as long as the result stays within this size
     * (about 2 km): fewer and larger downloads, and nothing is fetched twice where the margins overlap. The API
     * refuses an area with too many nodes; such an area is then split in four.
     */
    static final double MAX_SPAN_DEG = 0.02;
    /** Margin around the stops of a cell, in metres: enough to catch the platform, stop position and route ways. */
    static final double PAD_M = 150;
    /** Areas are not split below this size. */
    static final double MIN_SPAN_DEG = 0.0005;
    /** At most this many area requests per fetch, to be gentle with the API. */
    static final int MAX_BOXES = 300;
    /** At most this many route relations get their route masters looked up. */
    static final int MAX_PARENT_LOOKUPS = 100;

    /** Reads one area; replaceable in tests. */
    @FunctionalInterface
    interface BoxReader {
        DataSet read(Bounds b) throws OsmTransferException;
    }

    static BoxReader boxReader = b -> new BoundingBoxDownloader(b).parseOsm(NullProgressMonitor.INSTANCE);

    private OsmApiFallback() {
    }

    /** Outcome of {@link #downloadAround}. */
    record AreaDownload(DataSet dataSet, int boxes, int failedBoxes, int skippedBoxes, String lastError) {
        boolean complete() {
            return failedBoxes == 0 && skippedBoxes == 0;
        }
    }

    /** Returns the areas to download around the stops: {@link #PAD_M} around each, joined where they overlap. */
    static List<OsmCacheDb.BBox> boxesAround(Collection<double[]> coords) {
        return clusterBoxes(coords, PAD_M, MAX_SPAN_DEG);
    }

    /**
     * Groups points that lie close together.
     *
     * @param coords the points, as {lat, lon}
     * @param padMetres the margin wanted around each point
     * @param maxSpanDeg no area gets wider or higher than this, in degrees of latitude (the width is scaled to the
     * same distance), unless a single point's margin already is
     * @return areas that cover every point with its margin. Two areas are joined when they overlap and the result
     * stays within the size limit, so only areas at that limit still overlap, by their margins.
     */
    static List<OsmCacheDb.BBox> clusterBoxes(Collection<double[]> coords, double padMetres, double maxSpanDeg) {
        // the points sorted west to east, then south to north: neighbours meet early, and the result is stable
        List<double[]> points = new ArrayList<>(coords);
        points.sort(Comparator.<double[]>comparingDouble(c -> c[1]).thenComparingDouble(c -> c[0]));
        List<double[]> boxes = new ArrayList<>();
        for (double[] c : points) {
            double padLat = org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils.latDeltaDegrees(padMetres);
            double padLon = org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils.lonDeltaDegrees(padMetres, c[0]);
            boxes.add(new double[] {c[0] - padLat, c[1] - padLon, c[0] + padLat, c[1] + padLon});
        }
        boolean joined = true;
        while (joined) {
            joined = false;
            for (int i = 0; i < boxes.size(); i++) {
                double[] a = boxes.get(i);
                double maxLonSpan = maxSpanDeg / Math.max(0.01, Math.cos(Math.toRadians((a[0] + a[2]) / 2)));
                for (int j = boxes.size() - 1; j > i; j--) {
                    double[] b = boxes.get(j);
                    if (b[1] > a[3] || b[3] < a[1] || b[0] > a[2] || b[2] < a[0]) {
                        continue; // apart
                    }
                    double minLat = Math.min(a[0], b[0]);
                    double minLon = Math.min(a[1], b[1]);
                    double maxLat = Math.max(a[2], b[2]);
                    double maxLon = Math.max(a[3], b[3]);
                    boolean inside = minLat == a[0] && minLon == a[1] && maxLat == a[2] && maxLon == a[3];
                    if (inside || (maxLat - minLat <= maxSpanDeg && maxLon - minLon <= maxLonSpan)) {
                        a[0] = minLat;
                        a[1] = minLon;
                        a[2] = maxLat;
                        a[3] = maxLon;
                        boxes.remove(j);
                        joined = true;
                    }
                }
            }
        }
        List<OsmCacheDb.BBox> out = new ArrayList<>();
        for (double[] e : boxes) {
            out.add(new OsmCacheDb.BBox(e[0], e[1], e[2], e[3]));
        }
        return out;
    }

    /**
     * Downloads the areas around the given stop coordinates and, for route relations with one of the given
     * {@code gtfs:route_id}s or line numbers as {@code ref}, their route masters.
     */
    static AreaDownload downloadAround(Collection<double[]> coords, Collection<String> gtfsRouteIds,
        Collection<String> lineRefs, Consumer<String> progress) {
        return downloadAround(coords, gtfsRouteIds, lineRefs, progress, ds -> { });
    }

    /**
     * As {@link #downloadAround(Collection, Collection, Collection, Consumer)}, handing each area to
     * {@code arrived} as soon as it is downloaded, so that it can be shown while the rest is still coming.
     */
    static AreaDownload downloadAround(Collection<double[]> coords, Collection<String> gtfsRouteIds,
        Collection<String> lineRefs, Consumer<String> progress, Consumer<DataSet> arrived) {
        Set<String> refs = lineRefs.stream().filter(r -> r != null && !r.isBlank())
            .map(r -> r.trim().toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        List<OsmCacheDb.BBox> boxes = boxesAround(coords);
        int skipped = Math.max(0, boxes.size() - MAX_BOXES);
        if (skipped > 0) {
            boxes = boxes.subList(0, MAX_BOXES);
        }
        DataSet all = new DataSet();
        int failed = 0;
        String lastError = null;
        int done = 0;
        for (OsmCacheDb.BBox box : boxes) {
            progress.accept(tr("OSM cache: downloading area {0} of {1} from the OSM API…", ++done, boxes.size()));
            DataSet one = new DataSet();
            try {
                download(box, one);
            } catch (OsmTransferException e) {
                Logging.warn(e);
                failed++;
                lastError = e.getMessage();
            }
            // what came, even of an area that was split and failed in part
            if (!one.allPrimitives().isEmpty()) {
                merge(all, one);
                arrived.accept(one);
            }
        }
        // the API's map call returns the routes of the stops, but not the route masters of those routes
        List<Relation> routes = all.getRelations().stream()
            .filter(r -> "route".equals(r.get("type")) && (gtfsRouteIds.contains(r.get("gtfs:route_id"))
                || (r.get("ref") != null && Arrays.stream(r.get("ref").split(";"))
                    .anyMatch(x -> refs.contains(x.trim().toLowerCase(Locale.ROOT))))))
            .limit(MAX_PARENT_LOOKUPS).toList();
        for (Relation r : routes) {
            try {
                DataSet masters = new OsmServerBackreferenceReader(r.getUniqueId(), OsmPrimitiveType.RELATION)
                    .parseOsm(NullProgressMonitor.INSTANCE);
                merge(all, masters);
                arrived.accept(masters);
            } catch (OsmTransferException e) {
                Logging.warn(e);
                lastError = e.getMessage();
            }
        }
        return new AreaDownload(all, boxes.size(), failed, skipped, lastError);
    }

    /** Downloads one area into {@code target}, splitting it in four when the API finds it too big. */
    static void download(OsmCacheDb.BBox box, DataSet target) throws OsmTransferException {
        DataSet ds;
        try {
            ds = readWithRetry(box);
        } catch (OsmApiException e) {
            double latSpan = box.maxLat() - box.minLat();
            double lonSpan = box.maxLon() - box.minLon();
            // 400: too many nodes or area too large
            if (e.getResponseCode() == 400 && Math.max(latSpan, lonSpan) > MIN_SPAN_DEG) {
                double midLat = (box.minLat() + box.maxLat()) / 2;
                double midLon = (box.minLon() + box.maxLon()) / 2;
                download(new OsmCacheDb.BBox(box.minLat(), box.minLon(), midLat, midLon), target);
                download(new OsmCacheDb.BBox(box.minLat(), midLon, midLat, box.maxLon()), target);
                download(new OsmCacheDb.BBox(midLat, box.minLon(), box.maxLat(), midLon), target);
                download(new OsmCacheDb.BBox(midLat, midLon, box.maxLat(), box.maxLon()), target);
                return;
            }
            throw e;
        }
        merge(target, ds);
    }

    /** Waits and tries again when the API says "too many requests" or is briefly unavailable. */
    private static DataSet readWithRetry(OsmCacheDb.BBox box) throws OsmTransferException {
        Bounds b = new Bounds(box.minLat(), box.minLon(), box.maxLat(), box.maxLon());
        long pause = 2000;
        for (int attempt = 1; ; attempt++) {
            try {
                return boxReader.read(b);
            } catch (OsmApiException e) {
                int code = e.getResponseCode();
                if ((code != 429 && code != 503 && code != 504) || attempt >= 3) {
                    throw e;
                }
                try {
                    Thread.sleep(pause);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
                pause *= 2;
            }
        }
    }

    private static void merge(DataSet target, DataSet source) {
        new DataSetMerger(target, source).merge();
    }

    /**
     * Fetches objects by id (ways with their nodes). Objects that no longer exist are not in the result (or are
     * invisible), which {@link OsmCacheUpdater#applyRefresh} reads as "deleted".
     */
    static DataSet fetchByIds(List<OsmCacheDb.ObjRef> refs, boolean fullRelations) throws OsmTransferException {
        MultiFetchServerObjectReader reader = MultiFetchServerObjectReader.create();
        reader.setRecurseDownAppended(true);
        // relation/full: with the ways and nodes, for route shapes
        reader.setRecurseDownRelations(fullRelations);
        for (OsmCacheDb.ObjRef r : refs) {
            reader.append(new SimplePrimitiveId(r.id(), switch (r.type()) {
                case "n" -> OsmPrimitiveType.NODE;
                case "w" -> OsmPrimitiveType.WAY;
                default -> OsmPrimitiveType.RELATION;
            }));
        }
        DataSet ds = reader.parseOsm(NullProgressMonitor.INSTANCE);
        if (!reader.getMissingPrimitives().isEmpty()) {
            Logging.info("PT cache: " + reader.getMissingPrimitives().size() + " object(s) no longer exist on the server");
        }
        return ds;
    }
}
