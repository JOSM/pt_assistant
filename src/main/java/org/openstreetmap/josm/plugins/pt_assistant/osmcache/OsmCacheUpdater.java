// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.DataSetMerger;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.event.AbstractDatasetChangedEvent;
import org.openstreetmap.josm.data.osm.event.DataChangedEvent;
import org.openstreetmap.josm.data.osm.event.DataSetListenerAdapter;
import org.openstreetmap.josm.data.osm.event.DatasetEventManager;
import org.openstreetmap.josm.data.osm.event.DatasetEventManager.FireMode;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerAddEvent;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerChangeListener;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerOrderChangeEvent;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerRemoveEvent;
import org.openstreetmap.josm.gui.layer.GpxLayer;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.progress.NullProgressMonitor;
import org.openstreetmap.josm.io.IllegalDataException;
import org.openstreetmap.josm.io.OsmReader;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison;
import org.openstreetmap.josm.plugins.pt_assistant.utils.OverpassServer;
import org.openstreetmap.josm.plugins.pt_assistant.utils.OverpassStatus;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbBridge;
import org.openstreetmap.josm.tools.HttpClient;
import org.openstreetmap.josm.tools.Logging;

/**
 * Keeps {@link OsmCacheDb} up to date: ingests whatever is in the loaded OSM layers (initially and whenever
 * data is downloaded), and fetches stops and routes that are not known yet from Overpass, limited to the
 * bounding box of the GTFS feed.
 *
 * <p>All cache work runs, one job at a time, on a single background thread ({@link #submit}). Taking over the
 * mapper's own uploads has a thread of its own ({@link #submitUpload}), so that it never waits for a download or
 * another long job: it is stored at once, also when JOSM is closed soon after.
 */
public final class OsmCacheUpdater {

    /** Above this many missing stop ids, all tagged stops in the feed's box are fetched instead of a long regex. */
    static final int MAX_LISTED_STOPS = 2000;
    /** The route values of public transport, for a regular expression in a query. */
    static final String PT_MODES = String.join("|", RouteUtils.PT_MODES);
    /** The highway values no bus stops on, left out of the ways downloaded next to the stops. */
    static final String NOT_FOR_VEHICLES = "footway|path|cycleway|steps|pedestrian|bridleway|corridor|elevator|"
        + "platform|proposed|construction|abandoned|razed|via_ferrata";
    /** Ids per regex in the Overpass query; keeps each regex a manageable size. */
    static final int IDS_PER_REGEX = 300;

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pt_assistant-osm-cache");
        t.setDaemon(true);
        return t;
    });
    private static final ExecutorService UPLOAD_WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pt_assistant-osm-cache-uploads");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicBoolean RESCAN_QUEUED = new AtomicBoolean();
    /** Everything downloaded since the last {@link #takeDownloaded}: like any download, it belongs in a layer. */
    private static DataSet downloaded = new DataSet();
    /** Where downloads go as they arrive, while "Do all" shows them in a layer; null: kept for later. */
    private static java.util.function.Consumer<DataSet> liveSink;
    private static DataSetListenerAdapter listener;

    private OsmCacheUpdater() {
    }

    /** A unit of cache work. */
    @FunctionalInterface
    public interface Job {
        void run() throws Exception;
    }

    /** Keeps what was downloaded, to be put in the data layer ({@link #takeDownloaded}). */
    static void keepDownloaded(DataSet answer) {
        if (answer == null || answer.allPrimitives().isEmpty()) {
            return;
        }
        DataSet shown = forLayer(answer);
        java.util.function.Consumer<DataSet> sink;
        synchronized (OsmCacheUpdater.class) {
            sink = liveSink;
            if (sink == null) {
                new DataSetMerger(downloaded, shown).merge();
                return;
            }
        }
        sink.accept(shown);
    }

    /**
     * Returns a copy of a download as it goes to the data layer: without the stop_position nodes that came only
     * because they lie near a stop or are in its stop area, and are neither on a way of the download nor a member
     * of one of its routes. On the map those would be loose nodes, which the validator reports. The cache gets them
     * all the same. A node that is in the layer already stays as it is there.
     */
    static DataSet forLayer(DataSet answer) {
        DataSet copy = new DataSet(answer);
        for (org.openstreetmap.josm.data.osm.Node node : new ArrayList<>(copy.getNodes())) {
            if (node.isIncomplete() || !node.hasTag("public_transport", "stop_position")
                || node.isReferredByWays(1)) {
                continue;
            }
            List<OsmPrimitive> referrers = node.getReferrers();
            if (referrers.stream().anyMatch(r -> r.hasTag("type", "route"))) {
                continue;
            }
            if (referrers.isEmpty()) {
                copy.removePrimitive(node);
            } else {
                // a member of a stop area: the relation keeps its member, as one that is not loaded
                org.openstreetmap.josm.data.osm.NodeData placeholder =
                    new org.openstreetmap.josm.data.osm.NodeData(node.getUniqueId());
                placeholder.setIncomplete(true);
                node.load(placeholder);
            }
        }
        return copy;
    }

    /**
     * Hands every download to {@code sink} as soon as it arrives, starting with what was kept so far; null goes
     * back to keeping them for {@link #takeDownloaded}. The sink is called on the cache thread.
     */
    public static synchronized void streamDownloadsTo(java.util.function.Consumer<DataSet> sink) {
        liveSink = sink;
        if (sink != null && !downloaded.allPrimitives().isEmpty()) {
            sink.accept(takeDownloaded());
        }
    }

    /**
     * Returns everything downloaded for the cache since the last call (stops, routes with their ways, the roads and
     * stop_positions next to the stops), to merge into the data layer; afterwards it is no longer kept here.
     */
    public static synchronized DataSet takeDownloaded() {
        DataSet d = downloaded;
        downloaded = new DataSet();
        return d;
    }

    /**
     * Finds and stores, for every stop in a complete download, the way(s) next to it and its stop_position
     * ({@link StopAdjacency}).
     */
    static void storeAdjacency(DataSet answer) throws SQLException {
        OsmCacheDb.storeStopAdjacency(adjacency(answer, stop -> true));
    }

    private static OsmCacheDb.ObjRef ref(OsmPrimitive p) {
        return new OsmCacheDb.ObjRef(OsmCacheDb.typeCode(p), p.getUniqueId());
    }

    private static List<StopAdjacency.Result> adjacency(DataSet answer,
        java.util.function.Predicate<OsmPrimitive> which) {
        answer.getReadLock().lock();
        try {
            return StopAdjacency.of(answer.allPrimitives().stream()
                .filter(p -> !p.isNew() && !p.isIncomplete() && p.isVisible() && OsmCacheDb.isStop(p)
                    && which.test(p)).toList());
        } finally {
            answer.getReadLock().unlock();
        }
    }

    /** Runs a job on the cache thread, after the jobs submitted before it. Failures are logged and shown. */
    public static void submit(Job job) {
        WORKER.submit(() -> run(job));
    }

    /**
     * Runs a job that takes over an upload, at once: not after the jobs on the cache thread, which may take long.
     * It runs alongside them; the database is shared by taking turns per write, and a stored version is only
     * replaced by a newer one, so a download running at the same time cannot undo it.
     */
    static void submitUpload(Job job) {
        UPLOAD_WORKER.submit(() -> run(job));
    }

    private static void run(Job job) {
        try {
            job.run();
        } catch (Exception e) {
            Logging.warn(e);
            OsmCacheStatus.set(tr("OSM cache: update failed ({0})", e.getMessage()));
        }
    }

    /**
     * Starts following data changes in all OSM layers. Safe to call more than once; if DuckDB is not available yet
     * (e.g. its plugin loads later) a later call registers.
     */
    public static synchronized void register() {
        if (listener != null || !DuckDbBridge.isAvailable()) {
            return;
        }
        listener = new DataSetListenerAdapter(OsmCacheUpdater::onDataEvent);
        DatasetEventManager.getInstance().addDatasetListener(listener, FireMode.IN_EDT_CONSOLIDATED);
        MainApplication.getLayerManager().addLayerChangeListener(new LayerChangeListener() {
            @Override
            public void layerAdded(LayerAddEvent e) {
                if (e.getAddedLayer() instanceof OsmDataLayer) {
                    scheduleRescan();
                }
            }

            @Override
            public void layerRemoving(LayerRemoveEvent e) {
                // nothing to do: the cache keeps what was downloaded
            }

            @Override
            public void layerOrderChanged(LayerOrderChangeEvent e) {
                // nothing to do
            }
        });
        org.openstreetmap.josm.actions.UploadAction.registerUploadHook(new UploadWatch(), true);
        org.openstreetmap.josm.gui.util.GuiHelper.runInEDT(SavedRoutes::register);
        submit(() -> LearnedHops.learn(OsmCacheDb.loadLearnedHops()));
        scheduleRescan();
    }

    private static void onDataEvent(AbstractDatasetChangedEvent event) {
        if (event instanceof DataChangedEvent dce && dce.getEvents() == null) {
            // (consolidated) bulk change, e.g. a download merged into a layer, or the end of an upload
            if (UploadWatch.dataSetChanged(event.getDataset())) {
                // what was uploaded no longer counts as edits kept for the layer's file
                SavedRoutes.uploaded(event.getDataset());
            }
            scheduleRescan();
            return;
        }
        Collection<? extends OsmPrimitive> changed = event.getPrimitives();
        if (changed == null || changed.stream().anyMatch(p -> OsmCacheDb.isServerCopy(p))) {
            scheduleRescan();
        } else if (changed.stream().anyMatch(p -> OsmCacheDb.kindOf(p) == OsmCacheDb.Kind.ROUTE)) {
            // a route that is being created or fixed: not server state, but its hops are worth remembering
            scheduleLearn();
        }
    }

    private static final AtomicBoolean LEARN_QUEUED = new AtomicBoolean();
    /** Routes that were new or edited at some point in this session; still learned from once they are uploaded. */
    private static final Map<Relation, Long> EDITED = Collections.synchronizedMap(new WeakHashMap<>());
    /** What each of those routes looked like when it was last learned from. */
    private static final Map<Relation, Long> LEARNED = Collections.synchronizedMap(new WeakHashMap<>());

    /** Schedules a (coalesced) look at the routes that were created or edited, see {@link #learnFromLayers}. */
    public static void scheduleLearn() {
        if (!LEARN_QUEUED.compareAndSet(false, true)) {
            return;
        }
        submit(() -> {
            LEARN_QUEUED.set(false);
            learnFromLayers();
        });
    }

    /**
     * Learns the hops ({@link LearnedHops}) of the routes that were created or edited in the loaded layers, and of
     * those again once they are uploaded. A route whose own GPX track is loaded and that follows it for less than
     * {@link LearnedHops#TRUSTED_SHARE} teaches nothing. Call on the cache thread.
     */
    static void learnFromLayers() throws SQLException {
        List<GpxRouteComparison.TrackEntry> tracks = new ArrayList<>();
        for (GpxLayer layer : MainApplication.getLayerManager().getLayersOfType(GpxLayer.class)) {
            if (layer.data != null) {
                tracks.addAll(GpxRouteComparison.extractTracks(layer.data, layer.getName()));
            }
        }
        Map<Long, List<LearnedHops.Hop>> learned = new LinkedHashMap<>();
        for (OsmDataLayer layer : MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class)) {
            DataSet ds = layer.getDataSet();
            ds.getReadLock().lock();
            try {
                learnFrom(ds, tracks, learned);
            } finally {
                ds.getReadLock().unlock();
            }
        }
        if (!learned.isEmpty()) {
            LearnedHops.learn(learned);
            OsmCacheDb.storeLearnedHops(learned);
        }
    }

    /** Adds to {@code learned} the hops of the created or edited routes of a data set; call under its read lock. */
    static void learnFrom(DataSet ds, List<GpxRouteComparison.TrackEntry> tracks,
        Map<Long, List<LearnedHops.Hop>> learned) {
        for (Relation r : ds.getRelations()) {
            if (r.isDeleted() || r.isIncomplete() || OsmCacheDb.kindOf(r) != OsmCacheDb.Kind.ROUTE
                || OsmCacheDb.isCacheDateMarker(r.get(OsmCacheDb.MARKER_KEY))
                || !(r.isNew() || r.isModified() || EDITED.containsKey(r))) {
                continue;
            }
            Long previousId = EDITED.put(r, r.getUniqueId());
            long signature = 31L * tracks.size() + r.getUniqueId();
            for (RelationMember m : r.getMembers()) {
                signature = signature * 31 + m.getMember().getUniqueId() * 7 + m.getRole().hashCode();
            }
            Long before = LEARNED.put(r, signature);
            if (before != null && before == signature) {
                continue;
            }
            if (previousId != null && previousId != r.getUniqueId()) {
                // uploaded since: what was learned under its temporary id is learned again under the new one
                learned.put(previousId, List.of());
            }
            double share = LearnedHops.gpxShare(r, tracks);
            learned.put(r.getUniqueId(), share < LearnedHops.TRUSTED_SHARE ? List.of() : LearnedHops.hopsOf(r, share));
        }
    }

    /** Schedules a (coalesced) background ingest of all loaded OSM layers. */
    public static void scheduleRescan() {
        if (!RESCAN_QUEUED.compareAndSet(false, true)) {
            return;
        }
        submit(() -> {
            RESCAN_QUEUED.set(false);
            rescanLayers();
            // an upload turns the routes that were edited into server copies, with new ids
            learnFromLayers();
        });
    }

    /**
     * Ingests all loaded OSM layers. Call on the cache thread. Only objects that changed since they were last
     * ingested in this session are written; cached objects that were deleted on the server or are no longer PT
     * objects are removed.
     */
    static void rescanLayers() throws SQLException {
        int stops = 0;
        int routes = 0;
        int masters = 0;
        int areas = 0;
        int removed = 0;
        boolean any = false;
        // re-read: another JOSM instance may have changed the cache
        Set<Long> cached = OsmCacheDb.cachedKeysCopy(true);
        for (OsmDataLayer layer : MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class)) {
            File file = layer.getAssociatedFile();
            // data from a file is only as current as the file; data downloaded in this session is current now
            boolean fresh = file == null;
            Instant fetchedAt = fresh ? Instant.now()
                : file.lastModified() > 0 ? Instant.ofEpochMilli(file.lastModified()) : Instant.EPOCH;
            List<OsmCacheDb.Snapshot> snaps = new ArrayList<>();
            List<OsmPrimitive> gone = new ArrayList<>();
            DataSet ds = layer.getDataSet();
            ds.getReadLock().lock();
            try {
                for (OsmPrimitive p : ds.allPrimitives()) {
                    if (!OsmCacheDb.isServerCopy(p)) {
                        continue;
                    }
                    if (p.isVisible() && OsmCacheDb.isRelevant(p)) {
                        if (OsmCacheDb.needsIngest(p, fresh)) {
                            snaps.add(OsmCacheDb.snapshot(p));
                        }
                    } else if (cached.contains(OsmCacheDb.key(p))) {
                        gone.add(p);
                    }
                }
            } finally {
                ds.getReadLock().unlock();
            }
            if (snaps.isEmpty() && gone.isEmpty()) {
                continue;
            }
            if (!any) {
                OsmCacheStatus.set(tr("OSM cache: updating from loaded data layers…"));
                any = true;
            }
            OsmCacheDb.IngestResult r = OsmCacheDb.ingestSnapshots(snaps, fetchedAt, fresh);
            stops += r.stops();
            routes += r.routes();
            masters += r.routeMasters();
            areas += r.stopAreas();
            removed += OsmCacheDb.remove(gone);
        }
        if (any) {
            OsmCacheStatus.set(tr("OSM cache up to date, stored from the data layers. Stops: {0}, routes: {1}, route masters: {2}, "
                + "stop areas: {3}. Removed: {4}.", stops, routes, masters, areas, removed));
        }
    }

    // ------------------------------------------------------------ Overpass

    /**
     * Blocking: fetches the feed's stops and routes that are not cached yet from Overpass, limited to the feed's
     * bounding box, and stores the result. Call on the cache thread.
     *
     * @param stopKeys the OSM keys holding the feed's stop ids ({@link OsmCacheDb#feedStopKeys})
     * @param lineRefs the public line numbers of the routes (GTFS route_short_name): OSM routes are found as the
     * routes through the stops with one of these as {@code ref}, since few carry {@code gtfs:route_id}
     * @return the ingest result, or null if there was nothing to fetch
     */
    public static OsmCacheDb.IngestResult fetchMissing(String feedId, List<String> stopKeys,
        Collection<String> gtfsStopIds, Collection<String> gtfsRouteIds, Collection<String> lineRefs)
        throws SQLException, IOException, IllegalDataException {
        OsmCacheDb.BBox bbox = OsmCacheDb.feedBBox(feedId);
        if (bbox == null) {
            OsmCacheStatus.set(tr("OSM cache: the GTFS feed has no stops with coordinates; not querying Overpass."));
            return null;
        }
        Set<String> stops = OsmCacheDb.missingStopIds(feedId, gtfsStopIds);
        Set<String> routes = OsmCacheDb.missingRouteIds(feedId, gtfsRouteIds);
        // stops cached before their adjacent ways and stop_position were stored: asked for once more
        Set<String> unlinked = OsmCacheDb.unlinkedStopIds(feedId, gtfsStopIds);
        unlinked.removeAll(stops);
        if (stops.isEmpty() && routes.isEmpty() && unlinked.isEmpty()) {
            OsmCacheStatus.set(tr("OSM cache: nothing missing for these GTFS stops and routes."));
            return null;
        }
        boolean allStops = stops.size() + unlinked.size() > MAX_LISTED_STOPS;
        OsmCacheStatus.set(allStops
            ? trn("OSM cache: fetching all stops of the feed''s area and {0} route from Overpass ({1})…",
                "OSM cache: fetching all stops of the feed''s area and {0} routes from Overpass ({1})…",
                routes.size(), routes.size(), OverpassServer.name())
            : trn("OSM cache: fetching {0} stop and its routes from Overpass ({1})…",
                "OSM cache: fetching {0} stops and their routes from Overpass ({1})…",
                stops.size(), stops.size(), OverpassServer.name()));
        // the routes are found through their stops, so then all stops of the variants are asked for
        Set<String> queryStops = new LinkedHashSet<>(stops);
        queryStops.addAll(unlinked);
        if (!routes.isEmpty()) {
            queryStops.addAll(gtfsStopIds);
        }
        Map<String, Set<String>> keyValues = OsmCacheDb.stopKeyValues(feedId, stopKeys, queryStops);
        String query = buildQuery(bbox.grow(OsmCacheDb.BBOX_MARGIN_DEG), keyValues, routes,
            routes.isEmpty() ? List.of() : lineRefs, allStops);
        Logging.debug(query);

        String overpassProblem = null;
        OsmCacheDb.IngestResult stored = null;
        try {
            OverpassResult result = runOverpass(query);
            OsmCacheStatus.set(trn("OSM cache: picking the stops and routes out of {0} downloaded object…",
                "OSM cache: picking the stops and routes out of {0} downloaded objects…",
                result.dataSet().allPrimitives().size(),
                result.dataSet().allPrimitives().size()));
            // keep whatever came, even from an incomplete answer
            stored = OsmCacheDb.ingest(result.dataSet().allPrimitives());
            overpassProblem = result.error();
            if (overpassProblem == null) {
                // only from a complete answer: a stop whose roads did not come would be stored as having none
                storeAdjacency(result.dataSet());
            }
            keepDownloaded(result.dataSet());
        } catch (IOException | IllegalDataException e) {
            Logging.warn(e);
            overpassProblem = e.getMessage();
        }
        if (overpassProblem == null) {
            OsmCacheDb.recordFetchAttempt(feedId, "stop", stops);
            OsmCacheDb.recordFetchAttempt(feedId, "route", routes);
            OsmCacheStatus.set(tr("OSM cache up to date, fetched from Overpass. Stops: {0}, routes: {1}, route masters: {2}, "
                + "stop areas: {3}.", stored.stops(), stored.routes(), stored.routeMasters(),
                stored.stopAreas()));
            return stored;
        }

        // Overpass failed or answered only partly: the main API, around the stops (it cannot search by tag).
        // For missing routes, the stops of their variants are used: the API returns the routes of those stops.
        Set<String> aroundStops = new LinkedHashSet<>(stops);
        if (!routes.isEmpty()) {
            aroundStops.addAll(gtfsStopIds);
        }
        List<double[]> coords = OsmCacheDb.gtfsStopCoords(feedId, aroundStops);
        OsmCacheStatus.set(trn("OSM cache: Overpass failed ({0}); downloading the areas around {1} stop from the "
            + "OSM API instead…", "OSM cache: Overpass failed ({0}); downloading the areas around {1} stops from the "
            + "OSM API instead…", coords.size(), overpassProblem, coords.size()));
        OsmApiFallback.AreaDownload d = OsmApiFallback.downloadAround(coords, routes, lineRefs, OsmCacheStatus::set,
            OsmCacheUpdater::keepDownloaded);
        if (d.boxes() > 0 && d.failedBoxes() == d.boxes()) {
            String msg = tr("Overpass failed ({0}) and so did the OSM API ({1}).", overpassProblem, d.lastError());
            OsmCacheStatus.set(tr("OSM cache: {0}", msg));
            throw new IOException(msg);
        }
        OsmCacheStatus.set(trn("OSM cache: picking the stops and routes out of {0} downloaded object…",
            "OSM cache: picking the stops and routes out of {0} downloaded objects…",
            d.dataSet().allPrimitives().size(),
            d.dataSet().allPrimitives().size()));
        OsmCacheDb.IngestResult api = OsmCacheDb.ingest(d.dataSet().allPrimitives());
        if (d.complete()) {
            // the API returns everything in the boxes around the stops, so also the roads next to them
            storeAdjacency(d.dataSet());
        }
        if (d.complete()) {
            OsmCacheDb.recordFetchAttempt(feedId, "stop", stops);
            OsmCacheDb.recordFetchAttempt(feedId, "route", routes);
            OsmCacheStatus.set(tr("OSM cache up to date, fetched from the OSM API. Stops: {0}, routes: {1}, route masters: {2}, "
                + "stop areas: {3}.", api.stops(), api.routes(), api.routeMasters(), api.stopAreas())
                + " " + trn("The OSM API was asked for {0} area.", "The OSM API was asked for {0} areas.",
                    d.boxes(), d.boxes()));
        } else {
            OsmCacheStatus.set(tr("OSM cache: fetched from the OSM API. Stops: {0}, routes: {1}.", api.stops(), api.routes())
                + " " + trn("{0} of {1} area could not be downloaded ({2}).",
                    "{0} of {1} areas could not be downloaded ({2}).", d.boxes() + d.skippedBoxes(),
                    d.failedBoxes() + d.skippedBoxes(), d.boxes() + d.skippedBoxes(), d.lastError())
                + " " + tr("The download will be tried again later."));
        }
        return api;
    }

    /**
     * Blocking: asks Overpass for everything OSM has for one line now, by its tags and not by what the cache knows:
     * the stops with the GTFS stop ids of its variants, their stop areas, the routes with its GTFS route id, the
     * routes through those stops with its public number, the routes of the operator with that number, their route
     * masters and ways, and the roads next to the stops. Only inside the box around the stops of the line. The
     * answer goes to the layer ({@link #keepDownloaded}) and into the cache. Call on the cache thread.
     *
     * <p>Also the platforms around the stops that have no reference of the feed, and the routes with the number of the
     * line that call there, of any operator: they are what the feed's stops and routes are matched with.
     *
     * @param stopMetres how far a platform may be from a stop of the feed to be its own
     * @param operator the value of the operator tag of the routes; if empty, the routes of any operator with the
     *     number of the line are asked for; null to look only by ids and stops
     * @return the answer, or null if Overpass is not available or gave no usable answer: then nothing changed
     */
    public static DataSet refreshLine(String feedId, List<String> stopKeys, Collection<String> gtfsStopIds,
        Collection<String> gtfsRouteIds, Collection<String> lineRefs, double stopMetres, String operator)
        throws SQLException {
        if (!OverpassStatus.usable()) {
            return null;
        }
        List<double[]> stopCoords = OsmCacheDb.gtfsStopCoords(feedId, gtfsStopIds);
        OsmCacheDb.BBox box = boxAround(stopCoords);
        if (box == null) {
            return null;
        }
        Map<String, Set<String>> keyValues = OsmCacheDb.stopKeyValues(feedId, stopKeys,
            new LinkedHashSet<>(gtfsStopIds));
        String query = buildQuery(box.grow(OsmCacheDb.BBOX_MARGIN_DEG), keyValues, gtfsRouteIds, lineRefs, false,
            operator, stopCoords, stopMetres);
        Logging.debug(query);
        OsmCacheStatus.set(tr("OSM cache: getting what OSM has now for line {0} from Overpass ({1})…",
            String.join(", ", lineRefs), OverpassServer.name()));
        OverpassResult result;
        try {
            result = runOverpass(query);
        } catch (IOException | IllegalDataException e) {
            Logging.warn(e);
            return null;
        }
        // keep whatever came, even from an incomplete answer
        OsmCacheDb.ingest(result.dataSet().allPrimitives());
        if (result.error() == null) {
            storeAdjacency(result.dataSet());
            OsmCacheDb.recordFetchAttempt(feedId, "stop", new LinkedHashSet<>(gtfsStopIds));
            OsmCacheDb.recordFetchAttempt(feedId, "route", new LinkedHashSet<>(gtfsRouteIds));
        }
        keepDownloaded(result.dataSet());
        return result.dataSet();
    }

    /** Returns the box around these {lat, lon} points, or null if there are none. */
    static OsmCacheDb.BBox boxAround(Collection<double[]> coords) {
        if (coords.isEmpty()) {
            return null;
        }
        double minLat = 90;
        double minLon = 180;
        double maxLat = -90;
        double maxLon = -180;
        for (double[] c : coords) {
            minLat = Math.min(minLat, c[0]);
            maxLat = Math.max(maxLat, c[0]);
            minLon = Math.min(minLon, c[1]);
            maxLon = Math.max(maxLon, c[1]);
        }
        return new OsmCacheDb.BBox(minLat, minLon, maxLat, maxLon);
    }

    /**
     * Gets objects by id: from Overpass, or, if that fails or answers only partly, from the main OSM API.
     *
     * @throws IOException if both fail
     */
    private static DataSet fetchByIds(List<OsmCacheDb.ObjRef> refs, boolean withRouteWays) throws IOException {
        String overpassProblem;
        try {
            OverpassResult result = runOverpass(buildRefreshQuery(refs, withRouteWays));
            if (result.error() == null) {
                return result.dataSet();
            }
            overpassProblem = result.error();
        } catch (IOException | IllegalDataException e) {
            Logging.warn(e);
            overpassProblem = e.getMessage();
        }
        OsmCacheStatus.set(trn("OSM cache: Overpass failed ({0}); asking the OSM API for {1} object instead…",
            "OSM cache: Overpass failed ({0}); asking the OSM API for {1} objects instead…",
            refs.size(), overpassProblem, refs.size()));
        try {
            return OsmApiFallback.fetchByIds(refs, withRouteWays);
        } catch (org.openstreetmap.josm.io.OsmTransferException e) {
            throw new IOException(tr("Overpass failed ({0}) and so did the OSM API ({1}).", overpassProblem,
                e.getMessage()), e);
        }
    }

    /** Cached objects not confirmed for this long are checked against the server again. */
    static final java.time.Duration REFRESH_AFTER = java.time.Duration.ofDays(7);
    /** At most this many objects are checked per feed sync, oldest first. */
    static final int MAX_REFRESH = 5000;
    /** Ids per {@code node(id:...)} statement. */
    static final int IDS_PER_STATEMENT = 1000;

    /**
     * Blocking: checks the feed's cached objects that were not confirmed for {@link #REFRESH_AFTER} against
     * the server (Overpass, or the OSM API if Overpass fails). Objects that still exist are refreshed; objects that
     * were deleted on the server or are no longer PT objects are removed from the cache. Only old objects are
     * checked, so that Overpass lagging behind a recent upload cannot remove anything. Call on the cache thread.
     *
     * @return the number of objects removed
     */
    public static int refreshStale(String feedId) throws SQLException, IOException {
        List<OsmCacheDb.ObjRef> stale = OsmCacheDb.staleObjects(feedId, Instant.now().minus(REFRESH_AFTER),
            MAX_REFRESH);
        if (stale.isEmpty()) {
            return 0;
        }
        OsmCacheStatus.set(trn("OSM cache: checking {0} cached object older than {1} days against the server…",
            "OSM cache: checking {0} cached objects older than {1} days against the server…",
            stale.size(), stale.size(), REFRESH_AFTER.toDays()));
        DataSet answer;
        try {
            answer = fetchByIds(stale, false);
        } catch (IOException e) {
            OsmCacheStatus.set(tr("OSM cache: {0} Nothing removed.", e.getMessage()));
            throw e;
        }
        // for the cache only: these are objects of the whole area, not of what is being worked on
        int removed = applyRefresh(stale, answer);
        OsmCacheStatus.set(trn("OSM cache: checked {0} old object; {1}", "OSM cache: checked {0} old objects; {1}", stale.size(), stale.size(),
            trn("{0} was deleted or retagged on the server and was removed.",
            "{0} were deleted or retagged on the server and were removed.", removed, removed)));
        return removed;
    }

    /**
     * Blocking: as {@link #refreshStale(String)}, but only for the cached objects of these GTFS stops and routes:
     * what the mapper is looking at, and not thousands of objects of the whole area. Call on the cache thread.
     *
     * @return the number of objects removed
     */
    public static int refreshStale(String feedId, Collection<String> gtfsStopIds, Collection<String> gtfsRouteIds,
        Collection<String> lineRefs) throws SQLException, IOException {
        java.time.LocalDate before = java.time.LocalDate.now(java.time.ZoneId.systemDefault()).minusDays(REFRESH_AFTER.toDays());
        List<OsmCacheDb.ObjRef> stale = OsmCacheDb.collect(feedId, gtfsStopIds, gtfsRouteIds, lineRefs).stream()
            .filter(o -> o.fetched().isBefore(before))
            .map(o -> new OsmCacheDb.ObjRef(o.type(), o.id())).toList();
        if (stale.isEmpty()) {
            return 0;
        }
        OsmCacheStatus.set(trn("OSM cache: checking {0} cached object of these lines older than {1} days against "
            + "the server…", "OSM cache: checking {0} cached objects of these lines older than {1} days against "
            + "the server…", stale.size(), stale.size(), REFRESH_AFTER.toDays()));
        DataSet answer;
        try {
            answer = fetchByIds(stale, false);
        } catch (IOException e) {
            OsmCacheStatus.set(tr("OSM cache: {0} Nothing removed.", e.getMessage()));
            throw e;
        }
        keepDownloaded(answer);
        int removed = applyRefresh(stale, answer);
        OsmCacheStatus.set(trn("OSM cache: checked {0} old object.", "OSM cache: checked {0} old objects.",
            stale.size(), stale.size())
            + " " + trn("{0} was deleted or retagged on the server and was removed.",
                "{0} were deleted or retagged on the server and were removed.", removed, removed));
        return removed;
    }

    /**
     * Blocking: re-fetches the cached objects of these GTFS stops and routes (as {@link OsmCacheDb#collect} finds
     * them), from Overpass or, if that fails, the OSM API, so that what is put in a layer to be edited is current
     * server data and not a copy from the cache. All of them: an object that was fetched earlier today may have been
     * changed and uploaded since. Call on the cache thread.
     *
     * <p>Overpass can lag behind an upload. So where its answer lacks an object, or has an older version of it than
     * the cache, the OSM API is asked about that object; if the API does not answer either, the object stays as it
     * is in the cache.
     *
     * @return the number of objects that were checked
     * @throws IOException if neither Overpass nor the OSM API answered
     */
    public static int freshen(String feedId, Collection<String> gtfsStopIds, Collection<String> gtfsRouteIds,
        Collection<String> lineRefs) throws SQLException, IOException {
        return freshen(feedId, gtfsStopIds, gtfsRouteIds, lineRefs, null);
    }

    /**
     * Refreshes the cached objects of a feed, skipping those that the given data already has up to date.
     *
     * @param have what was fetched for the line just now ({@link #refreshLine}), or null: the objects that are in
     * it, in a version that is not older than the cached one, are not asked for again
     */
    public static int freshen(String feedId, Collection<String> gtfsStopIds, Collection<String> gtfsRouteIds,
        Collection<String> lineRefs, DataSet have) throws SQLException, IOException {
        List<OsmCacheDb.CachedObject> cached = OsmCacheDb.collect(feedId, gtfsStopIds, gtfsRouteIds, lineRefs);
        if (have != null) {
            // what the answer for the line lacks or is behind on: retagged, deleted, or a server that lags
            Set<OsmCacheDb.ObjRef> open = new HashSet<>(behind(cached, have));
            cached = cached.stream().filter(o -> open.contains(new OsmCacheDb.ObjRef(o.type(), o.id()))).toList();
        }
        List<OsmCacheDb.ObjRef> old = new ArrayList<>(cached.stream()
            .map(o -> new OsmCacheDb.ObjRef(o.type(), o.id())).toList());
        if (old.isEmpty()) {
            return 0;
        }
        OsmCacheStatus.set(trn("OSM cache: getting the current state of {0} cached object…",
            "OSM cache: getting the current state of {0} cached objects…", old.size(), old.size()));
        DataSet answer;
        try {
            // with the routes' ways, so that their shapes are stored too
            answer = fetchByIds(old, true);
        } catch (IOException e) {
            OsmCacheStatus.set(tr("OSM cache: {0}", e.getMessage()));
            throw e;
        }
        List<OsmCacheDb.ObjRef> behind = behind(cached, answer);
        if (!behind.isEmpty()) {
            OsmCacheStatus.set(trn("OSM cache: asking the OSM API about {0} object the first answer lacks or has "
                + "an older version of…", "OSM cache: asking the OSM API about {0} objects the first answer lacks or has "
                + "an older version of…", behind.size(), behind.size()));
            try {
                new DataSetMerger(answer, OsmApiFallback.fetchByIds(behind, true)).merge();
            } catch (org.openstreetmap.josm.io.OsmTransferException | RuntimeException e) {
                // not confirmed: they keep their place in the cache, and their date
                Logging.warn(e);
                old.removeAll(behind);
            }
        }
        keepDownloaded(answer);
        int removed = applyRefresh(old, answer);
        OsmCacheStatus.set(trn("OSM cache: {0} object brought up to date; {1}",
        "OSM cache: {0} objects brought up to date; {1}",
        old.size() - removed, old.size() - removed,
        trn("{0} no longer exists on the server.", "{0} no longer exist on the server.", removed, removed)));
        return old.size();
    }

    /**
     * Returns the cached objects that {@code answer} lacks or has an older version of: the answer may be from a
     * server that is behind.
     */
    static List<OsmCacheDb.ObjRef> behind(List<OsmCacheDb.CachedObject> cached, DataSet answer) {
        List<OsmCacheDb.ObjRef> behind = new ArrayList<>();
        for (OsmCacheDb.CachedObject o : cached) {
            OsmPrimitive p = answer.getPrimitiveById(o.id(), OsmCacheDb.primitiveType(o.type()));
            if (p == null || p.isIncomplete() || p.getVersion() < o.version()) {
                behind.add(new OsmCacheDb.ObjRef(o.type(), o.id()));
            }
        }
        return behind;
    }

    /**
     * Stores a complete Overpass answer to a by-id query and removes the requested objects that are missing from it
     * (deleted on the server) or that are no longer PT objects.
     *
     * @return the number of objects removed
     */
    static int applyRefresh(List<OsmCacheDb.ObjRef> requested, DataSet answer) throws SQLException {
        OsmCacheDb.ingest(answer.allPrimitives());
        List<OsmCacheDb.ObjRef> gone = new ArrayList<>();
        for (OsmCacheDb.ObjRef r : requested) {
            OsmPrimitive p = answer.getPrimitiveById(r.id(), OsmCacheDb.primitiveType(r.type()));
            if (p == null || p.isIncomplete() || !p.isVisible() || !OsmCacheDb.isRelevant(p)) {
                gone.add(r);
            }
        }
        return OsmCacheDb.removeGone(gone);
    }

    /** Builds an Overpass query for objects by id (no bounding box: an object may have moved). */
    static String buildRefreshQuery(List<OsmCacheDb.ObjRef> refs) {
        return buildRefreshQuery(refs, false);
    }

    /**
     * Builds the query that fetches the given objects again, optionally with the ways of the relations.
     *
     * @param withRouteWays also return the ways of the relations (for route shapes)
     */
    static String buildRefreshQuery(List<OsmCacheDb.ObjRef> refs, boolean withRouteWays) {
        StringBuilder q = new StringBuilder("[out:xml][timeout:180];\n(\n");
        for (String type : List.of("n", "w", "r")) {
            List<Long> ids = refs.stream().filter(r -> r.type().equals(type)).map(OsmCacheDb.ObjRef::id).toList();
            String stmt = "n".equals(type) ? "node" : "w".equals(type) ? "way" : "rel";
            for (int i = 0; i < ids.size(); i += IDS_PER_STATEMENT) {
                q.append("  ").append(stmt).append("(id:").append(ids.subList(i, Math.min(ids.size(),
                    i + IDS_PER_STATEMENT)).stream().map(String::valueOf).collect(Collectors.joining(",")))
                    .append(");\n");
            }
        }
        q.append(")->.all;\n");
        if (withRouteWays) {
            q.append("(.all; way(r.all);)->.all;\n");
        }
        q.append(".all out meta;\nway.all->.allways;\nnode(w.allways);\nout meta qt;\n");
        return q.toString();
    }

    /** Parsed Overpass answer; {@code error} is set when Overpass reported a (runtime) error in a remark. */
    record OverpassResult(DataSet dataSet, String error) {
    }

    /**
     * Runs the query on Overpass. After Overpass failed once in this session it is not asked again: this throws at
     * once, and the callers fall back to the OSM API. A failure, or an answer that Overpass marks as incomplete,
     * is recorded in {@link OverpassStatus}.
     */
    static OverpassResult runOverpass(String query) throws IOException, IllegalDataException {
        if (!OverpassStatus.usable()) {
            throw new IOException(tr("not asked: Overpass failed earlier in this session ({0})",
                OverpassStatus.failure()));
        }
        try {
            OverpassResult result = runOverpassNow(query);
            if (result.error() != null) {
                OverpassStatus.failed(result.error());
            }
            return result;
        } catch (IOException e) {
            OverpassStatus.failed(e.getMessage());
            throw e;
        }
    }

    /** Overpass answered with an HTTP error. */
    static final class HttpStatusException extends IOException {
        private static final long serialVersionUID = 1L;
        private final int code;

        HttpStatusException(int code, String message) {
            super(message);
            this.code = code;
        }

        /** Returns whether the server has no room for the query now, but may have later. */
        boolean isServerBusy() {
            return code == 429 || code == 502 || code == 503 || code == 504;
        }

        /** Returns whether the query itself may be too much for the server; it cannot be told from being busy. */
        boolean isMaybeTooSlow() {
            return code == 504;
        }
    }

    /** Runs the query on Overpass, whether or not it failed before, and without recording a failure. */
    static OverpassResult runOverpassNow(String query) throws IOException, IllegalDataException {
        HttpClient client = HttpClient.create(new URL(OverpassServer.url() + "interpreter"), "POST")
            .setHeader("Content-Type", "application/x-www-form-urlencoded")
            .setRequestBody(("data=" + URLEncoder.encode(query, StandardCharsets.UTF_8))
                .getBytes(StandardCharsets.UTF_8));
        int queryTimeout = queryTimeoutSeconds(query);
        if (queryTimeout > 0) {
            // Overpass sends nothing until the query is done: wait as long as the server may run it
            client.setReadTimeout(Math.max(client.getReadTimeout(), (queryTimeout + 30) * 1000));
        }
        HttpClient.Response response = client.connect();
        byte[] body;
        try {
            int code = response.getResponseCode();
            if (code != 200) {
                String hint = code == 429 ? tr("too many requests, try again later")
                    : code == 504 ? tr("server busy or query too slow") : response.getResponseMessage();
                throw new HttpStatusException(code, tr("HTTP {0}: {1}", code, hint));
            }
            try (InputStream in = response.getContent()) {
                body = in.readAllBytes();
            }
        } finally {
            response.disconnect();
        }
        String error = remarkError(new String(body, StandardCharsets.UTF_8));
        return new OverpassResult(parseAnswer(body), error);
    }

    private static final Pattern QUERY_TIMEOUT = Pattern.compile("\\[timeout:(\\d+)\\]");

    /** Returns the server-side time limit that an Overpass QL query declares, in seconds, or 0 if none. */
    static int queryTimeoutSeconds(String query) {
        Matcher m = QUERY_TIMEOUT.matcher(query);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    private static final Pattern BOUNDS = Pattern.compile("<bounds?\\b[^>]*/>");

    /**
     * Reads an Overpass answer without the area it claims. Overpass puts the bounding box of the query in the answer
     * ({@code <bounds>}), and JOSM takes that for an area that was downloaded. The answer holds the routes and stops
     * that were asked for and what they use, not the roads of the area, so the area must not count as downloaded:
     * the routing helper would not fetch the roads there, and a way that the route has to turn into would be missing.
     */
    public static DataSet parseAnswer(byte[] body) throws IllegalDataException, IOException {
        String xml = BOUNDS.matcher(new String(body, StandardCharsets.UTF_8)).replaceAll("");
        return OsmReader.parseDataSet(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
            NullProgressMonitor.INSTANCE);
    }

    private static final Pattern REMARK = Pattern.compile("<remark>(.*?)</remark>", Pattern.DOTALL);

    /**
     * Overpass answers HTTP 200 even when the query timed out or ran out of memory; it then puts the error in a
     * {@code <remark>} element and the data is incomplete.
     *
     * @return the error text, or null if the answer is complete
     */
    static String remarkError(String xml) {
        Matcher m = REMARK.matcher(xml);
        while (m.find()) {
            String text = m.group(1).trim();
            if (text.toLowerCase(Locale.ROOT).contains("error")) {
                return text;
            }
        }
        return null;
    }

    /**
     * Builds one Overpass query that returns everything needed for the given GTFS stop and route ids, inside the
     * given box. Id lists are split into several regexes.
     *
     * @param allStops fetch every object with one of the stop keys in the box instead of listing the ids
     */
    static String buildQuery(OsmCacheDb.BBox bbox, Map<String, Set<String>> stopKeyValues,
        Collection<String> routeIds, Collection<String> lineRefs, boolean allStops) {
        return buildQuery(bbox, stopKeyValues, routeIds, lineRefs, allStops, null);
    }

    /**
     * Builds the query that fetches the objects of a feed in a box, optionally including routes of an operator.
     *
     * @param operator also the routes in the box with this operator and one of the line numbers; null: not
     */
    static String buildQuery(OsmCacheDb.BBox bbox, Map<String, Set<String>> stopKeyValues,
        Collection<String> routeIds, Collection<String> lineRefs, boolean allStops, String operator) {
        return buildQuery(bbox, stopKeyValues, routeIds, lineRefs, allStops, operator, List.of(), 0);
    }

    /**
     * As the other ones, also for the platforms around some places, whatever references they have.
     * <p>
     * The box is given to each statement that searches by tag, not to the whole query: a {@code route_master} has no
     * members with a position, so it is never in a box, and the ways of a route and the nodes of a way may lie partly
     * outside it.
     *
     * @param places {lat, lon} of the places
     * @param metres how far from them
     */
    static String buildQuery(OsmCacheDb.BBox bbox, Map<String, Set<String>> stopKeyValues, Collection<String> routeIds,
        Collection<String> lineRefs, boolean allStops, String operator, List<double[]> places, double metres) {
        String box = String.format(Locale.ROOT, "(%.6f,%.6f,%.6f,%.6f)",
            bbox.minLat(), bbox.minLon(), bbox.maxLat(), bbox.maxLon());
        StringBuilder q = new StringBuilder("[out:xml][timeout:180];\n");
        List<String> sets = new ArrayList<>();
        boolean anyStop = !places.isEmpty() || stopKeyValues.values().stream().anyMatch(v -> !v.isEmpty());
        if (!places.isEmpty()) {
            q.append("(nwr[\"public_transport\"=\"platform\"]" + box + "; nwr[\"highway\"=\"bus_stop\"]" + box + "; "
                + "nwr[\"railway\"~\"^(tram_stop|platform)$\"]" + box + ";)->.platforms;\n");
        }
        if (anyStop) {
            q.append("(\n");
            for (Map.Entry<String, Set<String>> e : stopKeyValues.entrySet()) {
                String k = escapeForOverpassString(e.getKey());
                if (allStops) {
                    q.append("  nwr[\"").append(k).append("\"]").append(box).append(";\n");
                } else {
                    for (String re : regexChunks(e.getValue())) {
                        q.append("  nwr[\"").append(k).append("\"~\"^(").append(re).append(")$\"]").append(box)
                            .append(";\n");
                    }
                }
            }
            for (double[] place : places) {
                q.append(String.format(Locale.ROOT, "  nwr.platforms(around:%.0f,%.6f,%.6f);%n", metres, place[0], place[1]));
            }
            q.append(")->.stops;\n");
            q.append("(rel(bn.stops)[\"public_transport\"=\"stop_area\"];"
                + " rel(bw.stops)[\"public_transport\"=\"stop_area\"];)->.areas;\n");
            sets.add(".stops;");
            sets.add(".areas;");
        }
        if (!routeIds.isEmpty()) {
            q.append("(\n");
            for (String re : regexChunks(routeIds)) {
                q.append("  rel[\"type\"=\"route\"][\"gtfs:route_id\"~\"^(").append(re).append(")$\"]").append(box)
                    .append(";\n");
            }
            // routes through the stops with the line's public number ("12" or "12;12a")
            List<String> refs = lineRefs.stream().filter(r -> r != null && !r.isBlank()).map(String::trim).toList();
            if (anyStop && !refs.isEmpty()) {
                for (String re : regexChunks(refs)) {
                    String filter = "[\"type\"=\"route\"][\"ref\"~\"(^|;) *(" + re + ") *(;|$)\",i]";
                    q.append("  rel(bn.stops)").append(filter).append(";\n");
                    q.append("  rel(bw.stops)").append(filter).append(";\n");
                }
            }
            if (operator != null && !operator.isBlank()) {
                // also where the stops of the route are not found by their ids: the operator's line of that number
                for (String re : regexChunks(refs)) {
                    q.append("  rel[\"type\"=\"route\"][\"operator\"=\"").append(escapeForOverpassString(operator))
                        .append("\"][\"ref\"~\"(^|;) *(").append(re).append(") *(;|$)\",i]").append(box).append(";\n");
                }
            } else if (operator != null) {
                // the operator is not known, and maybe no stop has an id of the feed: any line of that number here
                for (String re : regexChunks(refs)) {
                    q.append("  rel[\"type\"=\"route\"][\"route\"~\"^(").append(PT_MODES).append(")$\"][\"ref\"~\"(^|;) *(")
                        .append(re).append(") *(;|$)\",i]").append(box).append(";\n");
                }
            }
            q.append(")->.routes;\n");
            q.append("rel(br.routes)[\"type\"=\"route_master\"]->.masters;\n");
            q.append("node(r.routes)->.routenodes;\n");
            // all ways of the routes, so that their shape can be stored
            q.append("way(r.routes)->.routeways;\n");
            if (anyStop) {
                q.append("way.routeways[~\"^(public_transport|highway|railway)$\"~\"^(platform|bus_stop)$\"]->.routeplatforms;\n");
            }
            sets.add(".routes;");
            sets.add(".masters;");
            sets.add(".routenodes;");
            sets.add(".routeways;");
        }
        if (anyStop) {
            // what lies next to the stops: the roads and rails vehicles stop on, and the stop_positions
            q.append(routeIds.isEmpty() ? "(.stops;)->.near;\n" : "(.stops; .routenodes; .routeplatforms;)->.near;\n");
            q.append(String.format(Locale.ROOT, "way(around.near:%.0f)[highway][highway!~\"^(%s)$\"]->.nearways;%n",
                StopAdjacency.WAY_RADIUS_METRES, NOT_FOR_VEHICLES));
            q.append(String.format(Locale.ROOT,
                "way(around.near:%.0f)[railway~\"^(tram|rail|light_rail|subway|monorail)$\"]->.nearrails;%n",
                StopAdjacency.WAY_RADIUS_METRES));
            q.append(String.format(Locale.ROOT,
                "node(around.near:%.0f)[public_transport=stop_position]->.nearpos;%n",
                StopAdjacency.STOP_POSITION_RADIUS_METRES));
            q.append("node(r.areas)[public_transport=stop_position]->.areapos;\n");
            sets.add(".nearways;");
            sets.add(".nearrails;");
            sets.add(".nearpos;");
            sets.add(".areapos;");
        }
        q.append("(").append(String.join(" ", sets)).append(")->.all;\n");
        q.append(".all out meta;\n");
        q.append("way.all->.allways;\nnode(w.allways);\nout meta qt;\n");
        return q.toString();
    }

    /** Returns the escaped, sorted values joined with "|", in chunks of {@link #IDS_PER_REGEX}. */
    static List<String> regexChunks(Collection<String> values) {
        List<String> sorted = new ArrayList<>(new TreeSet<>(values));
        List<String> chunks = new ArrayList<>();
        for (int i = 0; i < sorted.size(); i += IDS_PER_REGEX) {
            chunks.add(sorted.subList(i, Math.min(sorted.size(), i + IDS_PER_REGEX)).stream()
                .map(OsmCacheUpdater::escapeForOverpassRegex).collect(Collectors.joining("|")));
        }
        return chunks;
    }

    /** Escapes a literal for an Overpass regex inside a double-quoted string. */
    static String escapeForOverpassRegex(String value) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ("\\.^$*+?()[]{}|".indexOf(c) >= 0) {
                sb.append("\\\\"); // regex backslash, itself escaped for the query string
            } else if (c == '"') {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /** Escapes a literal for a double-quoted Overpass string. */
    static String escapeForOverpassString(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
