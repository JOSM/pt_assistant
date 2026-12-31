// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsTripVariantCache.CachedVariant;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.GtfsTripVariantRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheTestAccess;
import org.openstreetmap.josm.spi.preferences.Config;

class GtfsTripVariantCacheTest {

    private static final String FEED = "feed-a";
    private static final LocalDate FEED_FIRST = LocalDate.of(2026, 12, 1);
    private static final LocalDate FEED_LAST = LocalDate.of(2027, 6, 30);

    @TempDir
    Path tempDir;

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
    }

    @BeforeEach
    void freshCache() {
        OsmCacheTestAccess.useDatabase(tempDir.resolve("osm_cache.duckdb"));
    }

    private static GtfsTripVariantRow row(String route, int idx, int trips, String shape, String firstTrip,
        LocalDate first, LocalDate last) {
        return new GtfsTripVariantRow(route, idx, List.of(route + "-a", route + "-b"), trips, shape, "",
            firstTrip, "Mo-Fr", first, last, FEED_FIRST, FEED_LAST);
    }

    @Test
    void storedRoutesAreReadFromTheCacheInTheFeedsOrder() throws Exception {
        // stored in an order that differs from the feed's: by route, most trips first, then by shape
        OsmCacheDb.replaceGtfsTripVariants(FEED, List.of("r2", "r1", "r0"), List.of(
            row("r2", 0, 5, "z", "t20", null, null),
            row("r1", 0, 3, "b", "t10", null, null),
            row("r1", 1, 9, "a", "t11", null, null),
            row("r1", 2, 3, "a", "t12", null, null)));

        // the feed is not read: every route asked for is stored, r0 as a route without variants
        List<CachedVariant> got = GtfsTripVariantCache.variants(FEED, null, List.of("r0", "r1", "r2"));
        assertEquals(List.of("t11", "t12", "t10", "t20"),
            got.stream().map(c -> c.variant().getTripIds().get(0)).toList());
        GtfsVariant v = got.get(0).variant();
        assertEquals("r1", v.getRouteId());
        assertEquals(List.of("r1-a", "r1-b"), v.getStopIds());
        assertEquals(9, v.getTripCount());
        assertEquals("a", v.getShapeId());
        assertEquals("Mo-Fr", got.get(0).openingHours());
    }

    @Test
    void variantsStoredWithTheOldOpeningHoursAreReadAgain() throws Exception {
        OsmCacheDb.replaceGtfsTripVariants(FEED, List.of("r1"), List.of(row("r1", 0, 5, "z", "t1", null, null)));
        assertEquals(Set.of(), OsmCacheDb.gtfsRoutesWithoutTripVariants(FEED, List.of("r1")));
        Path file = tempDir.resolve("osm_cache.duckdb");
        try (Connection conn = DuckDbBridge.openFileConnection(file); Statement st = conn.createStatement()) {
            // as a version before the one that has the hours after midnight on the right day left it
            st.execute("UPDATE cache_meta SET key = 'trip_variant_bays' WHERE key LIKE 'trip_variant_%'");
        }
        OsmCacheTestAccess.useDatabase(file);
        assertEquals(Set.of("r1"), OsmCacheDb.gtfsRoutesWithoutTripVariants(FEED, List.of("r1")));
        OsmCacheDb.replaceGtfsTripVariants(FEED, List.of("r1"), List.of());
        OsmCacheTestAccess.useDatabase(file);
        assertEquals(Set.of(), OsmCacheDb.gtfsRoutesWithoutTripVariants(FEED, List.of("r1")), "only once");
    }

    @Test
    void shortLivedUsesTheStoredDates() throws Exception {
        OsmCacheDb.replaceGtfsTripVariants(FEED, List.of("r1"), List.of(
            row("r1", 0, 9, "long", "t1", FEED_FIRST, FEED_LAST),
            row("r1", 1, 2, "short", "t2", LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 12)),
            row("r1", 2, 1, "nodates", "t3", null, null)));
        Map<String, CachedVariant> byShape = GtfsTripVariantCache.variants(FEED, null, List.of("r1")).stream()
            .collect(java.util.stream.Collectors.toMap(c -> c.variant().getShapeId(), c -> c));
        assertFalse(byShape.get("long").isShortLived(14));
        assertTrue(byShape.get("short").isShortLived(14));
        assertFalse(byShape.get("short").isShortLived(0));
        assertFalse(byShape.get("nodates").isShortLived(14));
    }

    @Test
    void rowsNumberTheVariantsPerRouteAndTakeTheirSchedules() {
        GtfsVariant a = new GtfsVariant("r1", List.of("s1", "s2"), 4, "sh1", "North", List.of("t1", "t2"));
        GtfsVariant b = new GtfsVariant("r1", List.of("s2"), 1, "", "", List.of("t3"));
        GtfsVariant c = new GtfsVariant("r2", List.of("s9"), 2, "sh2", "", List.of());
        GtfsModels.GtfsVariantSchedule schedA = new GtfsModels.GtfsVariantSchedule(0, 4, 10,
            GtfsModels.ScheduleCategory.values()[0], List.of(), "Mo-Fr 07:00-19:00", "", "", 0.0, List.of(),
            new double[7][24], new int[7][24], List.of(), FEED_FIRST, FEED_LAST, FEED_FIRST, FEED_LAST);

        List<GtfsTripVariantRow> rows = GtfsTripVariantCache.toRows(List.of(a, b, c), Map.of(0, schedA));
        assertEquals(new GtfsTripVariantRow("r1", 0, List.of("s1", "s2"), 4, "sh1", "North", "t1",
            "Mo-Fr 07:00-19:00", FEED_FIRST, FEED_LAST, FEED_FIRST, FEED_LAST), rows.get(0));
        // without a schedule: no opening hours and no dates
        assertEquals(new GtfsTripVariantRow("r1", 1, List.of("s2"), 1, "", "", "t3", "", null, null, null, null),
            rows.get(1));
        assertEquals(new GtfsTripVariantRow("r2", 0, List.of("s9"), 2, "sh2", "", "", "", null, null, null, null),
            rows.get(2));
    }
}
