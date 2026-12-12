// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.event.AbstractDatasetChangedEvent;
import org.openstreetmap.josm.data.osm.event.DataChangedEvent;
import org.openstreetmap.josm.data.osm.event.DatasetEventManager;
import org.openstreetmap.josm.data.osm.event.DatasetEventManager.FireMode;
import org.openstreetmap.josm.data.osm.event.DataSetListenerAdapter;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.progress.NullProgressMonitor;
import org.openstreetmap.josm.io.IllegalDataException;
import org.openstreetmap.josm.io.OsmReader;
import org.openstreetmap.josm.io.OverpassDownloadReader;
import org.openstreetmap.josm.tools.HttpClient;
import org.openstreetmap.josm.tools.Logging;

/**
 * Keeps {@link OsmCacheDb} up to date: ingests whatever is in the loaded OSM layers (initially and whenever
 * data is downloaded), and fetches stops and routes that are not known yet from Overpass in one query.
 */
public final class OsmCacheUpdater {

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pt_assistant-osm-cache");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicBoolean RESCAN_QUEUED = new AtomicBoolean();
    private static DataSetListenerAdapter listener;

    private OsmCacheUpdater() {
    }

    /** Starts following data changes in all OSM layers. Safe to call more than once. */
    public static synchronized void register() {
        if (listener != null || !org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbBridge.isAvailable()) {
            return;
        }
        listener = new DataSetListenerAdapter(e -> onDataEvent(e));
        DatasetEventManager.getInstance().addDatasetListener(listener, FireMode.IN_EDT_CONSOLIDATED);
        MainApplication.getLayerManager().addLayerChangeListener(
            new org.openstreetmap.josm.gui.layer.LayerManager.LayerChangeListener() {
                @Override
                public void layerAdded(org.openstreetmap.josm.gui.layer.LayerManager.LayerAddEvent e) {
                    if (e.getAddedLayer() instanceof OsmDataLayer) {
                        scheduleRescan();
                    }
                }

                @Override
                public void layerRemoving(org.openstreetmap.josm.gui.layer.LayerManager.LayerRemoveEvent e) {
                    // nothing to do: the cache keeps what was downloaded
                }

                @Override
                public void layerOrderChanged(org.openstreetmap.josm.gui.layer.LayerManager.LayerOrderChangeEvent e) {
                    // nothing to do
                }
            });
        scheduleRescan();
    }

    private static void onDataEvent(AbstractDatasetChangedEvent event) {
        if (event instanceof DataChangedEvent dce && dce.getEvents() == null) {
            // (consolidated) bulk change, e.g. a download merged into a layer
            scheduleRescan();
            return;
        }
        Collection<? extends OsmPrimitive> changed = event.getPrimitives();
        if (changed == null) {
            scheduleRescan();
        } else if (changed.stream().anyMatch(p -> OsmCacheDb.isServerState(p) && OsmCacheDb.isRelevant(p))) {
            scheduleRescan();
        }
    }

    /** Schedules a (coalesced) background ingest of all loaded OSM layers. */
    public static void scheduleRescan() {
        if (!RESCAN_QUEUED.compareAndSet(false, true)) {
            return;
        }
        WORKER.submit(() -> {
            RESCAN_QUEUED.set(false);
            try {
                rescanLayers();
            } catch (Exception e) {
                Logging.warn(e);
                OsmCacheStatus.set(tr("OSM cache: update failed ({0})", e.getMessage()));
            }
        });
    }

    private static void rescanLayers() throws SQLException {
        List<OsmPrimitive> prims = new ArrayList<>();
        for (OsmDataLayer layer : MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class)) {
            DataSet ds = layer.getDataSet();
            ds.getReadLock().lock();
            try {
                for (OsmPrimitive p : ds.allPrimitives()) {
                    if (OsmCacheDb.isServerState(p) && OsmCacheDb.isRelevant(p)) {
                        prims.add(p);
                    }
                }
            } finally {
                ds.getReadLock().unlock();
            }
        }
        if (prims.isEmpty()) {
            return;
        }
        OsmCacheStatus.set(tr("OSM cache: updating from loaded data layers…"));
        OsmCacheDb.IngestResult r = OsmCacheDb.ingest(prims);
        OsmCacheStatus.set(tr("OSM cache up to date: {0} stops, {1} routes, {2} route masters, {3} stop areas "
            + "from the data layers.", r.stops(), r.routes(), r.routeMasters(), r.stopAreas()));
    }

    // ------------------------------------------------------------ Overpass

    /**
     * Blocking: fetches the GTFS stops and route ids that are not cached yet with a single Overpass query and
     * stores the result. Call from a background thread; status updates are published through
     * {@link OsmCacheStatus}.
     *
     * @return the ingest result, or null if there was nothing to fetch
     */
    public static OsmCacheDb.IngestResult fetchMissing(Collection<String> gtfsStopIds,
        Collection<String> gtfsRouteIds) throws SQLException, IOException, IllegalDataException {
        Set<String> stops = OsmCacheDb.missingStopIds(gtfsStopIds);
        Set<String> routes = OsmCacheDb.missingRouteIds(gtfsRouteIds);
        if (stops.isEmpty() && routes.isEmpty()) {
            OsmCacheStatus.set(tr("OSM cache: nothing missing for these GTFS stops and routes."));
            return null;
        }
        OsmCacheStatus.set(tr("OSM cache: fetching {0} stop(s) and {1} route(s) from Overpass…",
            stops.size(), routes.size()));
        String query = buildQuery(stops, routes);
        Logging.debug(query);
        DataSet ds;
        try {
            String server = OverpassDownloadReader.OVERPASS_SERVER.get();
            if (!server.endsWith("/")) {
                server += "/";
            }
            HttpClient client = HttpClient.create(new URL(server + "interpreter"), "POST")
                .setHeader("Content-Type", "application/x-www-form-urlencoded")
                .setRequestBody(("data=" + URLEncoder.encode(query, StandardCharsets.UTF_8))
                    .getBytes(StandardCharsets.UTF_8));
            HttpClient.Response response = client.connect();
            try (InputStream in = response.getContent()) {
                ds = OsmReader.parseDataSet(in, NullProgressMonitor.INSTANCE);
            } finally {
                response.disconnect();
            }
        } catch (IOException | IllegalDataException e) {
            OsmCacheStatus.set(tr("OSM cache: Overpass request failed ({0})", e.getMessage()));
            throw e;
        }
        OsmCacheStatus.set(tr("OSM cache: storing {0} downloaded objects…", ds.allPrimitives().size()));
        OsmCacheDb.IngestResult result = OsmCacheDb.ingest(ds.allPrimitives());
        OsmCacheDb.recordFetchAttempt("stop", stops);
        OsmCacheDb.recordFetchAttempt("route", routes);
        OsmCacheStatus.set(tr("OSM cache up to date: fetched {0} stops, {1} routes, {2} route masters, "
            + "{3} stop areas from Overpass.", result.stops(), result.routes(), result.routeMasters(),
            result.stopAreas()));
        return result;
    }

    /** Builds one Overpass query that returns everything needed for the given GTFS stop and route ids. */
    static String buildQuery(Collection<String> stopIds, Collection<String> routeIds) {
        StringBuilder q = new StringBuilder("[out:xml][timeout:180];\n");
        List<String> sets = new ArrayList<>();
        if (!stopIds.isEmpty()) {
            String re = regexAlternatives(stopIds);
            q.append("(\n");
            for (String key : OsmCacheDb.STRONG_STOP_KEYS) {
                q.append("  nwr[\"").append(key).append("\"~\"^(").append(re).append(")$\"];\n");
            }
            q.append(")->.stops;\n");
            q.append("(rel(bn.stops)[\"public_transport\"=\"stop_area\"];"
                + " rel(bw.stops)[\"public_transport\"=\"stop_area\"];)->.areas;\n");
            sets.add(".stops;");
            sets.add(".areas;");
        }
        if (!routeIds.isEmpty()) {
            q.append("rel[\"type\"=\"route\"][\"gtfs:route_id\"~\"^(").append(regexAlternatives(routeIds))
                .append(")$\"]->.routes;\n");
            q.append("rel(br.routes)[\"type\"=\"route_master\"]->.masters;\n");
            q.append("node(r.routes)->.routenodes;\n");
            q.append("way(r.routes)[\"public_transport\"]->.routeplatforms;\n");
            sets.add(".routes;");
            sets.add(".masters;");
            sets.add(".routenodes;");
            sets.add(".routeplatforms;");
        }
        q.append("(").append(String.join(" ", sets)).append(")->.all;\n");
        q.append(".all out meta;\n");
        q.append("way.all->.allways;\nnode(w.allways);\nout meta qt;\n");
        return q.toString();
    }

    private static String regexAlternatives(Collection<String> values) {
        return new TreeSet<>(values).stream().map(OsmCacheUpdater::escapeForOverpassRegex)
            .collect(Collectors.joining("|"));
    }

    /** Escapes a literal for an Overpass regex inside a double-quoted string. */
    static String escapeForOverpassRegex(String value) {
        StringBuilder sb = new StringBuilder();
        for (char c : value.toCharArray()) {
            if ("\\.^$*+?()[]{}|".indexOf(c) >= 0) {
                sb.append("\\\\"); // regex backslash, itself escaped for the query string
            } else if (c == '"') {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString();
    }
}
