// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbGtfsFeed;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.tools.Logging;

/** Pushes the inspected GTFS data into the cache and completes the OSM side from Overpass. */
public final class OsmCacheGtfsSync {

    private static final java.util.Set<String> SYNCED_FEEDS = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private OsmCacheGtfsSync() {
    }

    /**
     * Runs in a new background thread: copies GTFS stops (once per feed) and the variants' stop sequences into the
     * cache, ingests the loaded data layers, then fetches unknown stops and routes from Overpass in one query.
     * Progress is reported through {@link OsmCacheStatus}.
     */
    public static void syncAsync(String feedId, DuckDbGtfsFeed feed, List<GtfsVariant> variants) {
        Thread t = new Thread(() -> {
            try {
                if (SYNCED_FEEDS.add(feedId)) {
                    OsmCacheStatus.set(tr("OSM cache: copying GTFS stops…"));
                    OsmCacheDb.syncGtfsStops(feedId, feed);
                }
                OsmCacheDb.syncGtfsVariants(feedId, variants);
                OsmCacheUpdater.scheduleRescan();
                Set<String> stopIds = new LinkedHashSet<>();
                Set<String> routeIds = new LinkedHashSet<>();
                for (GtfsVariant v : variants) {
                    stopIds.addAll(v.getStopIds());
                    routeIds.add(v.getRouteId());
                }
                fetchMissing(stopIds, routeIds);
            } catch (Exception e) {
                Logging.warn(e);
                SYNCED_FEEDS.remove(feedId);
                OsmCacheStatus.set(tr("OSM cache: update failed ({0})", e.getMessage()));
            }
        }, "pt_assistant-osm-cache-gtfs");
        t.setDaemon(true);
        t.start();
    }

    private static void fetchMissing(Collection<String> stopIds, Collection<String> routeIds) throws Exception {
        // let the layer rescan finish first so that already loaded objects are not downloaded again
        Thread.sleep(500);
        OsmCacheUpdater.fetchMissing(stopIds, routeIds);
    }
}
