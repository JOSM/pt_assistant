// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbBridge;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopRefRule;

/** Tests that the GTFS stops in the cache get their reference by the rule of the profile. */
class StopRefRuleInCacheTest {
    private static final String STOPS = "SELECT * FROM (VALUES ('S:123a', 'One', 50.0, 4.0, '77'), "
        + "('other', 'Two', 50.1, 4.0, '78'))";

    @TempDir
    Path tempDir;

    @AfterEach
    void resetDb() {
        OsmCacheDb.useDatabase(null);
    }

    @Test
    void theRuleSetsTheReferenceAndAChangeOfItIsNoticed() throws Exception {
        Assumptions.assumeTrue(DuckDbBridge.isAvailable(), "DuckDB JDBC not on test classpath");
        OsmCacheDb.useDatabase(tempDir.resolve("cache.duckdb"));
        GtfsOperatorProfile plain = GtfsOperatorProfile.GENERIC;
        GtfsOperatorProfile ruled = plain.withStopRefRule(GtfsStopRefRule.of("S:(\\d+)a", "$1"));

        OsmCacheDb.syncGtfsStops("f", STOPS, OsmCacheDb.feedStopKeys(plain), null);
        assertEquals(List.of(List.of("77"), List.of("78")), refs());
        assertTrue(OsmCacheDb.hasStopRefRule("f", plain));
        assertFalse(OsmCacheDb.hasStopRefRule("f", ruled));

        OsmCacheDb.syncGtfsStops("f", STOPS, OsmCacheDb.feedStopKeys(ruled), ruled.getStopRefRule());
        assertEquals(List.of(List.of("123"), List.of("78")), refs());
        assertTrue(OsmCacheDb.hasStopRefRule("f", ruled));
        assertFalse(OsmCacheDb.hasStopRefRule("f", plain));
        assertEquals(List.of("gtfs:stop_id", "ref"), OsmCacheDb.feedStopKeys(ruled));
    }

    private static List<List<String>> refs() throws Exception {
        return OsmCacheDb.select("SELECT stop_ref FROM gtfs_stop ORDER BY stop_name").rows();
    }
}
