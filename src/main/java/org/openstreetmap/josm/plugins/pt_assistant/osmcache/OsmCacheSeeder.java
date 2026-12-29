// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.io.IllegalDataException;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.BBox;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.ObjRef;
import org.openstreetmap.josm.plugins.pt_assistant.utils.OverpassServer;
import org.openstreetmap.josm.tools.Logging;

/**
 * Fills the OSM cache with the public transport in the area of a GTFS feed, for its modes of transport, or brings it
 * up to date as a whole. Start it only after the user agreed.
 *
 * <p>One request gets the whole area: the stops and stop areas, and the routes of these modes with their
 * route_masters. It leaves out the ways of the routes, which are most of the data (for Flanders 190000 ways with a
 * million nodes); they are downloaded with a line when the mapper works on it. When all of it arrived, what is in the
 * cache but not in OSM any more is removed.
 *
 * <p>If the request is too much for the server, the area is divided in two, and so on. What is still to come is then
 * divided as well: it would most likely be refused too, which can take minutes. A busy server is asked for the same
 * again later. Each request is a job of its own on the cache thread, so that other work with the cache goes on in
 * between. What arrived is kept, also if the download is stopped.
 */
public final class OsmCacheSeeder {

    /** How far around the stops of the feed is downloaded. */
    public static final double MARGIN_METRES = 200;
    /** How many times an area may be halved when a request is too much for the server. */
    static final int MAX_SPLITS = 6;
    /** How often a busy server is asked for the same. */
    static final int MAX_BUSY_ATTEMPTS = 7;
    /** How often a server that may be busy, or may find the request too much, is asked before splitting it. */
    static final int ATTEMPTS_BEFORE_SPLIT = 2;
    /** How often anything else that fails and cannot be split is tried. */
    static final int MAX_ATTEMPTS = 3;
    private static final int PAUSE_SECONDS = 1;
    private static final int FIRST_WAIT_SECONDS = 15;
    private static final int LONGEST_WAIT_SECONDS = 300;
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

    /** One request: the whole area or a part of it. */
    private record Step(BBox box, int splits, int attempts) {
        Step again() {
            return new Step(box, splits, attempts + 1);
        }

        /** Returns the two halves of this step, or an empty list if it is not to be split further. */
        List<Step> split() {
            return splits >= MAX_SPLITS ? List.of()
                : halves(box).stream().map(b -> new Step(b, splits + 1, 0)).toList();
        }
    }

    private final String feedId;
    private final List<BBox> areas;
    private final Set<String> modes;
    private final Source source;
    private final Scheduler scheduler;
    private final Instant started = Instant.now();
    private final Deque<Step> todo = new ArrayDeque<>();
    private final Set<ObjRef> stops = new HashSet<>();
    private final Set<ObjRef> routes = new HashSet<>();
    private int done;
    private double doneKm2;
    private boolean ended;
    private volatile boolean cancelled;

    OsmCacheSeeder(String feedId, List<BBox> areas, Collection<String> modes, Source source, Scheduler scheduler) {
        this.feedId = feedId;
        this.areas = List.copyOf(areas);
        this.modes = Set.copyOf(modes);
        this.source = source;
        this.scheduler = scheduler;
        areas.forEach(area -> todo.add(new Step(area, 0, 0)));
    }

    // ------------------------------------------------------------------ for the dialogs

    /**
     * Starts the download in the background.
     *
     * @param feedId the feed
     * @param areas the areas ({@link #area}): one, or those of some operators
     * @param modes the OSM {@code route} values whose routes are downloaded with their ways
     * @return false if a download is running already
     */
    public static synchronized boolean start(String feedId, List<BBox> areas, Collection<String> modes) {
        if (current != null) {
            return false;
        }
        current = new OsmCacheSeeder(feedId, areas, modes, OsmCacheUpdater::runOverpassNow,
            (seconds, job) -> CompletableFuture.delayedExecutor(seconds, TimeUnit.SECONDS)
                .execute(() -> OsmCacheUpdater.submit(job)));
        OsmCacheUpdater.submit(current::next);
        OsmCacheStatus.set(tr("OSM cache: downloading the public transport in the area of the feed…"));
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
            Step step = todo.poll();
            if (step == null) {
                finish();
                return;
            }
            report();
            run(step);
        } catch (SQLException | RuntimeException e) {
            end(tr("OSM cache: update failed ({0})", e.getMessage()));
            throw e;
        }
    }

    private void run(Step step) throws SQLException {
        String query = query(step.box(), modes);
        Logging.debug(query);
        boolean tooMuch = true;
        String error;
        try {
            OsmCacheUpdater.OverpassResult result = source.get(query);
            error = result.error();
            // what did arrive is current, even if the answer is incomplete
            OsmCacheDb.ingest(result.dataSet().allPrimitives());
            if (error == null) {
                arrived(result.dataSet());
                done++;
                doneKm2 += OsmStopBboxFetcher.estimateAreaKm2(step.box());
                scheduler.later(PAUSE_SECONDS, this::next);
                return;
            }
        } catch (OsmCacheUpdater.HttpStatusException e) {
            Logging.debug(e);
            if (e.isServerBusy() && !(e.isMaybeTooSlow() && step.attempts() + 1 >= ATTEMPTS_BEFORE_SPLIT)) {
                failed(step, List.of(), MAX_BUSY_ATTEMPTS, e.getMessage());
                return;
            }
            error = e.getMessage();
        } catch (SocketTimeoutException | IllegalDataException e) {
            Logging.debug(e);
            error = e.getMessage();
        } catch (IOException e) {
            // no connection: a smaller request would not get through either
            Logging.debug(e);
            tooMuch = false;
            error = e.getMessage();
        }
        failed(step, tooMuch ? step.split() : List.of(), MAX_ATTEMPTS, error);
    }

    /** Plans the parts of a request that failed or, if there are none, the same again. */
    private void failed(Step step, List<Step> parts, int maxAttempts, String error) {
        if (parts.isEmpty() && step.attempts() + 1 >= maxAttempts) {
            end(tr("OSM cache: the download of the area was given up ({0}). What had arrived is kept.", error));
            return;
        }
        int wait = Math.min(LONGEST_WAIT_SECONDS, FIRST_WAIT_SECONDS << step.attempts());
        if (!parts.isEmpty()) {
            divide(step, parts);
            OsmCacheStatus.set(trn("OSM cache: that was too much for Overpass at once ({0}); "
                    + "going on with smaller parts in {1} second.",
                "OSM cache: that was too much for Overpass at once ({0}); going on with smaller parts in {1} seconds.",
                wait, error, wait));
            scheduler.later(wait, this::next);
            return;
        }
        todo.addFirst(step.again());
        OsmCacheStatus.set(trn("OSM cache: Overpass did not deliver ({0}); trying again in {1} second.",
            "OSM cache: Overpass did not deliver ({0}); trying again in {1} seconds.", wait, error, wait));
        scheduler.later(wait, this::next);
    }

    /** Goes on with the parts of a request that was too much, and divides those that are as large and still to come. */
    private void divide(Step step, List<Step> parts) {
        double km2 = OsmStopBboxFetcher.estimateAreaKm2(step.box());
        List<Step> next = new ArrayList<>(parts);
        for (Step later : todo) {
            // halves are not exactly as large, since a degree of longitude is shorter to the north
            boolean asLarge = OsmStopBboxFetcher.estimateAreaKm2(later.box()) > 0.75 * km2;
            List<Step> halves = asLarge ? later.split() : List.of();
            next.addAll(halves.isEmpty() ? List.of(later) : halves);
        }
        todo.clear();
        todo.addAll(next);
    }

    private void arrived(DataSet answer) {
        for (OsmPrimitive p : answer.allNonDeletedPrimitives()) {
            if (p.isIncomplete() || p.isNew()) {
                continue;
            }
            if (OsmCacheDb.isStop(p)) {
                stops.add(new ObjRef(OsmCacheDb.typeCode(p), p.getUniqueId()));
            } else if (p instanceof Relation r && r.hasTag("type", "route")) {
                routes.add(new ObjRef("r", r.getUniqueId()));
            }
        }
    }

    /** Everything arrived: what the area has in the cache but not in OSM is gone. */
    private void finish() throws SQLException {
        // what the cache stored since then (an upload, say) may be missing from the answers without being gone
        Instant storedBefore = started.minus(OsmCacheDb.OVERPASS_LAG);
        int removed = 0;
        for (BBox area : areas) {
            removed += OsmCacheDb.reconcileRoutesInBbox(area, routes, storedBefore, modes)
                + OsmCacheDb.reconcileStopsInBbox(area, stops, storedBefore);
            OsmCacheDb.recordStopBboxFetch(area, stops.size());
            OsmCacheDb.recordAreaFetch(feedId, area, modes, routes.size());
        }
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

    private void report() {
        int all = done + todo.size() + 1;
        OsmCacheStatus.set(all == 1
            ? tr("OSM cache: downloading the stops and routes of the area from Overpass ({0})…", OverpassServer.name())
            : tr("OSM cache: downloading stops and routes from Overpass ({0}): part {1} of {2}, {3}% of the area is done",
                OverpassServer.name(), done + 1, all, percentDone()));
    }

    /** Returns how much of the area arrived. Unlike the number of parts, it never goes back. */
    private int percentDone() {
        double all = areas.stream().mapToDouble(OsmStopBboxFetcher::estimateAreaKm2).sum();
        return all <= 0 ? 0 : (int) Math.min(99, Math.round(100 * doneKm2 / all));
    }

    // ------------------------------------------------------------------ parts and query

    /** Divides a box in two across its longer side. */
    static List<BBox> halves(BBox box) {
        double lat = (box.minLat() + box.maxLat()) / 2;
        double lon = (box.minLon() + box.maxLon()) / 2;
        boolean wide = (box.maxLon() - box.minLon()) * Math.cos(Math.toRadians(lat)) > box.maxLat() - box.minLat();
        return wide
            ? List.of(new BBox(box.minLat(), box.minLon(), box.maxLat(), lon),
                new BBox(box.minLat(), lon, box.maxLat(), box.maxLon()))
            : List.of(new BBox(box.minLat(), box.minLon(), lat, box.maxLon()),
                new BBox(lat, box.minLon(), box.maxLat(), box.maxLon()));
    }

    /**
     * Builds the query for an area. The box is given to each selector, not to the whole query: a route_master is never
     * in a box, since it has no members with a position. Of the ways only the stops that are mapped as one are asked
     * for, not those of the routes.
     */
    static String query(BBox area, Collection<String> modes) {
        // a hair more, so that rounding leaves no gap between the parts
        BBox b = area.grow(1e-6);
        String box = String.format(Locale.ROOT, "(%.6f,%.6f,%.6f,%.6f)", b.minLat(), b.minLon(), b.maxLat(), b.maxLon());
        return "[out:xml][timeout:300];\n(\n" + OsmStopBboxFetcher.stopSelectors(box) + ")->.stops;\n"
            + "(rel(bn.stops)[\"public_transport\"=\"stop_area\"];"
            + " rel(bw.stops)[\"public_transport\"=\"stop_area\"];)->.areas;\n"
            + "rel[\"type\"=\"route\"][\"route\"~\"^(" + String.join("|", new TreeSet<>(modes)) + ")$\"]" + box
            + "->.routes;\n"
            + "rel(br.routes)[\"type\"=\"route_master\"]->.masters;\n"
            + "(.stops; .areas; .routes; .masters;)->.all;\n"
            + ".all out meta;\nway.all->.ways;\nnode(w.ways);\nout meta qt;\n";
    }
}
