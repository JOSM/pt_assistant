// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariantSchedule;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.BBox;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.GtfsTripVariantRow;

/**
 * Keeps the GTFS side of the trip-change check in the {@link OsmCacheDb}: which routes call inside a box, and the
 * stop patterns of each route with their schedule facts. Reading these from the feed scans {@code stop_times};
 * once stored, they are read from the feed again only for another feed, whose id differs (the id is a hash of the
 * feed's files). They do not depend on the operator profile: what does (stop names, the temporary limit) is
 * applied when they are used.
 */
final class GtfsTripVariantCache {

    /** The order of {@link DuckDbGtfsFeed#loadStopPatterns}: by route, most trips first, then by shape. */
    private static final Comparator<CachedVariant> VARIANT_ORDER = Comparator
        .comparing((CachedVariant c) -> c.variant().getRouteId())
        .thenComparing(Comparator.comparingInt((CachedVariant c) -> c.variant().getTripCount()).reversed())
        .thenComparing(c -> c.variant().getShapeId());

    /**
     * A stored variant with the schedule facts the trip-change check uses. Its {@link GtfsVariant#getTripIds()}
     * holds only the first trip id, which is what identifies a variant without a shape.
     */
    record CachedVariant(GtfsVariant variant, String openingHours, LocalDate firstDate, LocalDate lastDate,
        LocalDate feedFirstDate, LocalDate feedLastDate) {

        /** As {@link GtfsVariantSchedule#isShortLived(int)}. */
        boolean isShortLived(int maxDays) {
            return GtfsScheduleAnalyzer.isShortLived(firstDate, lastDate, feedFirstDate, feedLastDate, maxDays);
        }
    }

    private GtfsTripVariantCache() {
    }

    /**
     * Returns the ids of the routes with a trip calling at a stop inside {@code bbox}. The first call for a feed
     * stores the (route, stop) pairs of all its trips. Needs the feed's stops in the cache
     * ({@link OsmCacheDb#syncGtfsStops}).
     */
    static Set<String> routeIdsInBbox(String feedId, DuckDbGtfsFeed feed, BBox bbox) throws SQLException {
        if (!OsmCacheDb.hasGtfsRouteStops(feedId)) {
            OsmCacheDb.syncGtfsRouteStops(feedId, feed);
        }
        return OsmCacheDb.gtfsRouteIdsInBbox(feedId, bbox);
    }

    /**
     * Returns the variants of {@code routeIds} in the order of {@link DuckDbGtfsFeed#loadStopPatterns}, with all
     * of their trips ({@code minTrips} 1, no shorter variants dropped). Routes not stored yet are read from the
     * feed and stored first.
     */
    static List<CachedVariant> variants(String feedId, DuckDbGtfsFeed feed, Collection<String> routeIds)
        throws SQLException {
        Set<String> missing = OsmCacheDb.gtfsRoutesWithoutTripVariants(feedId, routeIds);
        if (!missing.isEmpty()) {
            OsmCacheDb.replaceGtfsTripVariants(feedId, missing, readFromFeed(feed, missing));
        }
        List<CachedVariant> out = new ArrayList<>();
        for (GtfsTripVariantRow r : OsmCacheDb.loadGtfsTripVariants(feedId, routeIds)) {
            out.add(fromRow(r));
        }
        // stable: variants that tie keep their stored position
        out.sort(VARIANT_ORDER);
        return out;
    }

    /** Reads the variants of {@code routeIds} and their schedules from the feed. */
    static List<GtfsTripVariantRow> readFromFeed(DuckDbGtfsFeed feed, Collection<String> routeIds)
        throws SQLException {
        List<GtfsVariant> variants = feed.loadStopPatterns(routeIds, false, 1);
        // variants that differ only in the bay of a terminus are one route: each has the schedule of all of them
        List<GtfsVariant> folded = feed.foldTerminusBays(variants);
        IdentityHashMap<GtfsVariant, GtfsVariantSchedule> schedules = new IdentityHashMap<>();
        for (GtfsVariantSchedule s : feed.loadSchedules(routeIds, folded)) {
            folded.get(s.getVariantIndex()).bayVariantsOrSelf().forEach(v -> schedules.put(v, s));
        }
        Map<Integer, GtfsVariantSchedule> schedByIndex = new HashMap<>();
        for (int i = 0; i < variants.size(); i++) {
            GtfsVariantSchedule s = schedules.get(variants.get(i));
            if (s != null) {
                schedByIndex.put(i, s);
            }
        }
        return toRows(variants, schedByIndex);
    }

    /** Turns variants and their schedules (by index into {@code variants}) into rows to store. */
    static List<GtfsTripVariantRow> toRows(List<GtfsVariant> variants,
        Map<Integer, GtfsVariantSchedule> schedByIndex) {
        List<GtfsTripVariantRow> rows = new ArrayList<>(variants.size());
        Map<String, Integer> nextIdx = new HashMap<>();
        for (int i = 0; i < variants.size(); i++) {
            GtfsVariant v = variants.get(i);
            GtfsVariantSchedule s = schedByIndex.get(i);
            int idx = nextIdx.merge(v.getRouteId(), 1, Integer::sum) - 1;
            String firstTrip = v.getTripIds().isEmpty() ? "" : GtfsModels.safe(v.getTripIds().get(0));
            rows.add(new GtfsTripVariantRow(v.getRouteId(), idx, v.getStopIds(), v.getTripCount(), v.getShapeId(),
                v.getHeadsign(), firstTrip, s == null ? "" : GtfsModels.safe(s.getOpeningHours()),
                s == null ? null : s.getFirstDate(), s == null ? null : s.getLastDate(),
                s == null ? null : s.getFeedFirstDate(), s == null ? null : s.getFeedLastDate()));
        }
        return rows;
    }

    private static CachedVariant fromRow(GtfsTripVariantRow r) {
        GtfsVariant v = new GtfsVariant(r.routeId(), r.stopIds(), r.tripCount(), r.shapeId(), r.headsign(),
            r.firstTripId().isEmpty() ? List.of() : List.of(r.firstTripId()));
        return new CachedVariant(v, r.openingHours(), r.firstDate(), r.lastDate(), r.feedFirstDate(),
            r.feedLastDate());
    }
}
