// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbGtfsFeed;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;

/** Pushes the inspected GTFS data into the cache and completes the OSM side from Overpass. */
public final class OsmCacheGtfsSync {

    private static final Set<String> SYNCED_FEEDS = ConcurrentHashMap.newKeySet();

    private OsmCacheGtfsSync() {
    }

    /**
     * Queues {@link #sync} on the cache thread, followed by a check of the old cached objects of these variants
     * ({@link OsmCacheUpdater#refreshStale}). Progress is reported through {@link OsmCacheStatus}.
     */
    public static void syncAsync(String feedId, DuckDbGtfsFeed feed, GtfsOperatorProfile profile,
        List<GtfsVariant> variants, Collection<String> lineRefs) {
        OsmCacheUpdater.register();
        OsmCacheUpdater.submit(() -> {
            sync(feedId, feed, profile, variants, lineRefs, false);
            // drop what was deleted or retagged on the server meanwhile
            Set<String> stopIds = new LinkedHashSet<>();
            Set<String> routeIds = new LinkedHashSet<>();
            for (GtfsVariant v : variants) {
                stopIds.addAll(v.getAllStopIds());
                routeIds.add(v.getRouteId());
            }
            OsmCacheUpdater.refreshStale(feedId, stopIds, routeIds, lineRefs);
        });
    }

    /**
     * Blocking; call on the cache thread ({@link OsmCacheUpdater#submit}). Copies the feed's stops and bounding box
     * (once per feed and session) and the variants' stop sequences into the cache, ingests the loaded data layers,
     * then fetches unknown stops and routes from Overpass within the feed's bounding box.
     *
     * @param lineRefs the public line numbers of the variants' routes (GTFS route_short_name)
     * @param fresh also re-fetch the variants' cached objects from the server, so that they are current
     */
    public static void sync(String feedId, DuckDbGtfsFeed feed, GtfsOperatorProfile profile,
        List<GtfsVariant> variants, Collection<String> lineRefs, boolean fresh) throws Exception {
        OsmCacheUpdater.register();
        List<String> stopKeys = OsmCacheDb.feedStopKeys(profile);
        Set<String> stopIds = new LinkedHashSet<>();
        Set<String> routeIds = new LinkedHashSet<>();
        for (GtfsVariant v : variants) {
            stopIds.addAll(v.getAllStopIds());
            routeIds.add(v.getRouteId());
        }
        if (SYNCED_FEEDS.add(feedId) || !OsmCacheDb.hasStopRefRule(feedId, profile)) {
            OsmCacheStatus.set(tr("OSM cache: copying GTFS stops…"));
            try {
                OsmCacheDb.syncGtfsStops(feedId, feed, profile);
            } catch (Exception e) {
                SYNCED_FEEDS.remove(feedId);
                throw e;
            }
        } else {
            // the profile (and so the stop keys) may have been changed in the dialog
            OsmCacheDb.setFeedStopKeys(feedId, stopKeys);
        }
        // a variant that stands for several bays of a terminus is stored as each of them
        OsmCacheDb.syncGtfsVariants(feedId, variants.stream()
            .flatMap(v -> v.getBayVariants().isEmpty() ? java.util.stream.Stream.of(v) : v.getBayVariants().stream())
            .toList());
        // same thread: the layers are stored before deciding what is missing
        OsmCacheUpdater.rescanLayers();
        // for editing: first what OSM has for the line now, found by its tags in the box around its stops
        org.openstreetmap.josm.data.osm.DataSet line = fresh ? OsmCacheUpdater.refreshLine(feedId, stopKeys, stopIds,
            routeIds, lineRefs, (profile == null ? GtfsOperatorProfile.GENERIC : profile).getStopMatchDistanceMeters(),
            operatorOf(feed, profile, routeIds)) : null;
        OsmCacheUpdater.fetchMissing(feedId, stopKeys, stopIds, routeIds, lineRefs);
        if (fresh) {
            // and what the cache knows for it that did not come with that
            OsmCacheUpdater.freshen(feedId, stopIds, routeIds, lineRefs, line);
        }
    }

    /** Returns the operator of these routes; empty if they have several or it is not known, null without a profile. */
    private static String operatorOf(DuckDbGtfsFeed feed, GtfsOperatorProfile profile, Set<String> routeIds)
        throws java.sql.SQLException {
        if (profile == null || profile.getAgencies().isEmpty()) {
            return profile == null ? null : profile.getOperatorTag();
        }
        List<String> operators = feed.loadRoutes().stream().filter(r -> routeIds.contains(r.getRouteId()))
            .map(r -> profile.forRoute(r).getOperatorTag()).distinct().toList();
        return operators.size() == 1 ? operators.get(0) : "";
    }
}
