// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.io.IOException;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.io.IllegalDataException;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.BBox;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.ObjRef;
import org.openstreetmap.josm.plugins.pt_assistant.utils.OverpassServer;
import org.openstreetmap.josm.tools.Logging;

/**
 * Fills the OSM cache with all public transport in the area of a GTFS feed, or brings it up to date as a whole. Start
 * it only after the user agreed: for a large feed this takes many requests to Overpass.
 *
 * <p>First the area is downloaded in tiles: the stops, stop areas, routes and route_masters, and the roads and rails
 * next to the stops. Then the ways of the routes are downloaded, for the modes of the feed only, some routes at a
 * time. When all of it arrived, what is in the cache but not in OSM any more is removed.
 *
 * <p>Each request is a job of its own on the cache thread, so that other work with the cache goes on in between. A
 * busy server is asked again later; a request that is too much for it is split. What arrived is kept, also if the
 * download is stopped.
 */
public final class OsmCacheSeeder {

    /** How far around the stops of the feed is downloaded. */
    public static final double MARGIN_METRES = 200;
    static final double TILE_LAT_DEG = 0.2;
    static final double TILE_LON_DEG = 0.3;
    /** How many times the sides of a tile may be halved when a request is too much for the server. */
    static final int MAX_SPLITS = 3;
    static final int ROUTES_PER_REQUEST = 40;
    /** How far around a tile is downloaded, so that what lies next to a stop on its edge comes with it. */
    private static final double TILE_MARGIN_DEG = 0.001;
    /** How often a busy server is asked for the same. */
    static final int MAX_BUSY_ATTEMPTS = 7;
    /** How often a server that may be busy, or may find the request too much, is asked before splitting it. */
    static final int ATTEMPTS_BEFORE_SPLIT = 3;
    /** How often anything else that fails and cannot be split is tried. */
    static final int MAX_ATTEMPTS = 3;
    private static final int PAUSE_SECONDS = 1;
    private static final int FIRST_WAIT_SECONDS = 15;
    private static final int LONGEST_WAIT_SECONDS = 300;
    /** All modes whose routes are recorded; the area then counts as downloaded for the trip changes of any feed. */
    private static final Set<String> ALL_MODES = Set.of("bus", "tram", "trolleybus", "train", "light_rail", "subway",
        "ferry", "coach", "share_taxi", "monorail", "funicular", "aerialway");

    private static volatile OsmCacheSeeder current;

    /** Sends a query to Overpass. */
    @FunctionalInterface
    interface Source {
        OsmCacheUpdater.OverpassResult get(String query) throws IOException, IllegalDataException;
    }

    /** Runs a job on the cache thread after some seconds. */
    @FunctionalInterface
    interface Scheduler {
        void later(int seconds, OsmCacheUpdater.Job job);
    }

    /** One request: a tile, or the ways of some routes if {@code tile} is null. */
    private record Step(BBox tile, List<Long> routes, int splits, int attempts) {
        static Step ofTile(BBox tile, int splits) {
            return new Step(tile, List.of(), splits, 0);
        }

        static Step ofRoutes(List<Long> routes) {
            return new Step(null, routes, 0, 0);
        }

        Step again() {
            return new Step(tile, routes, splits, attempts + 1);
        }

        /** Returns the parts of this step, or an empty list if it is not to be split further. */
        List<Step> split() {
            if (tile == null) {
                int half = routes.size() / 2;
                return half == 0 ? List.of()
                    : List.of(ofRoutes(routes.subList(0, half)), ofRoutes(routes.subList(half, routes.size())));
            }
            if (splits >= MAX_SPLITS) {
                return List.of();
            }
            return tiles(tile, (tile.maxLat() - tile.minLat()) / 2, (tile.maxLon() - tile.minLon()) / 2).stream()
                .map(t -> ofTile(t, splits + 1)).toList();
        }
    }

    private final String feedId;
    private final BBox bbox;
    private final Set<String> modes;
    private final Source source;
    private final Scheduler scheduler;
    private final Instant started = Instant.now();
    private final Deque<Step> todo = new ArrayDeque<>();
    private final Set<ObjRef> stops = new HashSet<>();
    private final Set<ObjRef> routes = new HashSet<>();
    /** The routes whose ways are to be downloaded, those of one line together: they share most of their ways. */
    private final Map<String, Long> routesByLine = new TreeMap<>();
    private boolean waysPhase;
    private int done;
    private boolean ended;
    private volatile boolean cancelled;

    OsmCacheSeeder(String feedId, BBox bbox, Collection<String> modes, Source source, Scheduler scheduler) {
        this.feedId = feedId;
        this.bbox = bbox;
        this.modes = Set.copyOf(modes);
        this.source = source;
        this.scheduler = scheduler;
        tiles(bbox, TILE_LAT_DEG, TILE_LON_DEG).forEach(t -> todo.add(Step.ofTile(t, 0)));
    }

    // ------------------------------------------------------------------ for the dialogs

    /**
     * Starts the download in the background.
     *
     * @param feedId the feed
     * @param bbox the area ({@link #area})
     * @param modes the OSM {@code route} values whose routes are downloaded with their ways
     * @return false if a download is running already
     */
    public static synchronized boolean start(String feedId, BBox bbox, Collection<String> modes) {
        if (current != null) {
            return false;
        }
        current = new OsmCacheSeeder(feedId, bbox, modes, OsmCacheUpdater::runOverpassNow,
            (seconds, job) -> CompletableFuture.delayedExecutor(seconds, TimeUnit.SECONDS)
                .execute(() -> OsmCacheUpdater.submit(job)));
        OsmCacheUpdater.submit(current::next);
        OsmCacheStatus.set(tr("OSM cache: downloading all public transport in the area of the feed…"));
        return true;
    }

    /** Returns whether a download is running. */
    public static boolean isRunning() {
        return current != null;
    }

    /** Stops the running download after the request it is waiting for. What arrived stays in the cache. */
    public static void stop() {
        OsmCacheSeeder running = current;
        if (running != null) {
            running.cancel();
            OsmCacheStatus.set(tr("OSM cache: stopping the download…"));
            // ends it now if it is waiting to try again, which can take minutes
            OsmCacheUpdater.submit(running::next);
        }
    }

    /** Returns the area to download for a feed whose stops lie in {@code stopsBox}. */
    public static BBox area(BBox stopsBox) {
        double lat = MARGIN_METRES / 111_320;
        double widest = Math.max(Math.abs(stopsBox.minLat()), Math.abs(stopsBox.maxLat()));
        double lon = lat / Math.max(0.01, Math.cos(Math.toRadians(widest)));
        return new BBox(Math.max(-90, stopsBox.minLat() - lat), Math.max(-180, stopsBox.minLon() - lon),
            Math.min(90, stopsBox.maxLat() + lat), Math.min(180, stopsBox.maxLon() + lon));
    }

    /** Returns the number of tiles an area is downloaded in. */
    public static int tileCount(BBox bbox) {
        return tiles(bbox, TILE_LAT_DEG, TILE_LON_DEG).size();
    }

    // ------------------------------------------------------------------ the steps

    void cancel() {
        cancelled = true;
    }

    /** Runs the next request and schedules the one after it. Call on the cache thread. */
    void next() throws SQLException {
        if (ended) {
            return;
        }
        try {
            if (cancelled) {
                end(tr("OSM cache: the download of the area was stopped. What had arrived is kept."));
                return;
            }
            if (todo.isEmpty() && !waysPhase) {
                waysPhase = true;
                List<Long> ids = new ArrayList<>(routesByLine.values());
                for (int i = 0; i < ids.size(); i += ROUTES_PER_REQUEST) {
                    todo.add(Step.ofRoutes(ids.subList(i, Math.min(ids.size(), i + ROUTES_PER_REQUEST))));
                }
                done = 0;
            }
            Step step = todo.poll();
            if (step == null) {
                finish();
                return;
            }
            report(step);
            run(step);
        } catch (SQLException | RuntimeException e) {
            end(tr("OSM cache: update failed ({0})", e.getMessage()));
            throw e;
        }
    }

    private void run(Step step) throws SQLException {
        String query = step.tile() == null ? routesQuery(step.routes()) : tileQuery(step.tile());
        Logging.debug(query);
        boolean busy = false;
        String error;
        try {
            OsmCacheUpdater.OverpassResult result = source.get(query);
            error = result.error();
            // what did arrive is current, even if the answer is incomplete
            OsmCacheDb.ingest(result.dataSet().allPrimitives());
            if (error == null) {
                if (step.tile() != null) {
                    tileArrived(step.tile(), result.dataSet());
                }
                done++;
                scheduler.later(PAUSE_SECONDS, this::next);
                return;
            }
        } catch (OsmCacheUpdater.HttpStatusException e) {
            Logging.debug(e);
            busy = e.isServerBusy() && !(e.isMaybeTooSlow() && step.attempts() + 1 >= ATTEMPTS_BEFORE_SPLIT);
            error = e.getMessage();
        } catch (IOException | IllegalDataException e) {
            Logging.debug(e);
            error = e.getMessage();
        }
        failed(step, busy, error);
    }

    private void failed(Step step, boolean busy, String error) {
        List<Step> parts = busy ? List.of() : step.split();
        if (parts.isEmpty() && step.attempts() + 1 >= (busy ? MAX_BUSY_ATTEMPTS : MAX_ATTEMPTS)) {
            end(tr("OSM cache: the download of the area was given up ({0}). What had arrived is kept.", error));
            return;
        }
        if (parts.isEmpty()) {
            todo.addFirst(step.again());
        } else {
            for (int i = parts.size() - 1; i >= 0; i--) {
                todo.addFirst(parts.get(i));
            }
        }
        int wait = Math.min(LONGEST_WAIT_SECONDS, FIRST_WAIT_SECONDS << step.attempts());
        OsmCacheStatus.set(trn("OSM cache: Overpass did not deliver ({0}); trying again in {1} second.",
            "OSM cache: Overpass did not deliver ({0}); trying again in {1} seconds.", wait, error, wait));
        scheduler.later(wait, this::next);
    }

    private void tileArrived(BBox tile, DataSet answer) throws SQLException {
        for (OsmPrimitive p : answer.allNonDeletedPrimitives()) {
            if (p.isIncomplete() || p.isNew()) {
                continue;
            }
            if (OsmCacheDb.isStop(p)) {
                stops.add(new ObjRef(OsmCacheDb.typeCode(p), p.getUniqueId()));
            } else if (p instanceof Relation r && r.hasTag("type", "route")
                    && routes.add(new ObjRef("r", r.getUniqueId())) && modes.contains(r.get("route"))) {
                routesByLine.put(String.join("|", r.get("route"), String.valueOf(r.get("operator")),
                    String.valueOf(r.get("ref")), String.valueOf(r.getUniqueId())), r.getUniqueId());
            }
        }
        // the roads next to a stop in the margin may be missing; that stop is for the tile it lies in
        OsmCacheUpdater.storeAdjacency(answer, p -> {
            LatLon at = p.getBBox().getCenter();
            return at != null && at.lat() >= tile.minLat() && at.lat() <= tile.maxLat()
                && at.lon() >= tile.minLon() && at.lon() <= tile.maxLon();
        });
    }

    /** Everything arrived: what the area has in the cache but not in OSM is gone. */
    private void finish() throws SQLException {
        // what the cache stored since then (an upload, say) may be missing from the answers without being gone
        Instant storedBefore = started.minus(OsmCacheDb.OVERPASS_LAG);
        int removed = OsmCacheDb.reconcileRoutesInBbox(bbox, routes, storedBefore)
            + OsmCacheDb.reconcileStopsInBbox(bbox, stops, storedBefore);
        OsmCacheDb.recordStopBboxFetch(bbox, stops.size());
        OsmCacheDb.recordRouteBboxFetch(bbox, routes.size());
        OsmCacheDb.recordAreaFetch(feedId, bbox, modes);
        end(tr("OSM cache: the area of the feed is complete.")
            + " " + trn("{0} stop.", "{0} stops.", stops.size(), stops.size())
            + " " + trn("{0} route.", "{0} routes.", routes.size(), routes.size())
            + (removed == 0 ? "" : " " + trn("{0} object that is gone from OSM was removed.",
                "{0} objects that are gone from OSM were removed.", removed, removed)));
    }

    private void end(String message) {
        ended = true;
        synchronized (OsmCacheSeeder.class) {
            if (current == this) {
                current = null;
            }
        }
        OsmCacheStatus.set(message);
    }

    private void report(Step step) {
        int all = done + todo.size() + 1;
        OsmCacheStatus.set(step.tile() != null
            ? tr("OSM cache: downloading stops and routes from Overpass ({0}), part {1} of {2}…",
                OverpassServer.name(), done + 1, all)
            : tr("OSM cache: downloading the ways of the routes from Overpass ({0}), part {1} of {2}…",
                OverpassServer.name(), done + 1, all));
    }

    // ------------------------------------------------------------------ tiles and queries

    /** Divides a box in tiles of at most the given size, all of the same size. */
    static List<BBox> tiles(BBox box, double latDeg, double lonDeg) {
        // a hair less, so that a box of exactly n tiles does not get one more by rounding
        int rows = Math.max(1, (int) Math.ceil((box.maxLat() - box.minLat()) / latDeg - 1e-9));
        int cols = Math.max(1, (int) Math.ceil((box.maxLon() - box.minLon()) / lonDeg - 1e-9));
        double height = (box.maxLat() - box.minLat()) / rows;
        double width = (box.maxLon() - box.minLon()) / cols;
        List<BBox> out = new ArrayList<>(rows * cols);
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                out.add(new BBox(box.minLat() + r * height, box.minLon() + c * width,
                    r == rows - 1 ? box.maxLat() : box.minLat() + (r + 1) * height,
                    c == cols - 1 ? box.maxLon() : box.minLon() + (c + 1) * width));
            }
        }
        return out;
    }

    /**
     * Builds the query for a tile. The box is given to each selector, not to the whole query: a route_master is never
     * in a box, since it has no members with a position.
     */
    static String tileQuery(BBox tile) {
        BBox b = tile.grow(TILE_MARGIN_DEG);
        String box = String.format(Locale.ROOT, "(%.6f,%.6f,%.6f,%.6f)", b.minLat(), b.minLon(), b.maxLat(), b.maxLon());
        return "[out:xml][timeout:180];\n(\n" + OsmStopBboxFetcher.stopSelectors(box) + ")->.stops;\n"
            + "(rel(bn.stops)[\"public_transport\"=\"stop_area\"];"
            + " rel(bw.stops)[\"public_transport\"=\"stop_area\"];)->.areas;\n"
            + "rel[\"type\"=\"route\"][\"route\"~\"^(" + String.join("|", new TreeSet<>(ALL_MODES)) + ")$\"]" + box
            + "->.routes;\n"
            + "rel(br.routes)[\"type\"=\"route_master\"]->.masters;\n"
            + String.format(Locale.ROOT, "way(around.stops:%.0f)[highway][highway!~\"^(%s)$\"]->.roads;%n",
                StopAdjacency.WAY_RADIUS_METRES, OsmCacheUpdater.NOT_FOR_VEHICLES)
            + String.format(Locale.ROOT, "way(around.stops:%.0f)[railway~\"^(tram|rail|light_rail|subway|monorail)$\"]"
                + "->.rails;%n", StopAdjacency.WAY_RADIUS_METRES)
            + "(.stops; .areas; .routes; .masters; .roads; .rails;)->.all;\n"
            + ".all out meta;\nway.all->.ways;\nnode(w.ways);\nout meta qt;\n";
    }

    /** Builds the query for some routes with all their ways and stops, so that their path can be stored. */
    static String routesQuery(Collection<Long> ids) {
        return "[out:xml][timeout:180];\nrel(id:"
            + ids.stream().map(String::valueOf).collect(Collectors.joining(",")) + ")->.routes;\n"
            + "node(r.routes)->.nodes;\nway(r.routes)->.ways;\n(.routes; .nodes; .ways;);\nout meta;\n"
            + "node(w.ways);\nout meta qt;\n";
    }
}
