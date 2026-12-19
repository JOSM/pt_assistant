// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbBridge;
import org.openstreetmap.josm.spi.preferences.Config;

/** What was learned from routes survives in the cache, as far as it exists on the server. */
class LearnedHopsStoreTest {
    @TempDir
    Path tempDir;

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
    }

    @Test
    void storesReplacesAndLoads() throws Exception {
        assumeTrue(DuckDbBridge.isAvailable());
        OsmCacheDb.useDatabase(tempDir.resolve("osm_cache.duckdb"));
        LearnedHops.Hop trusted = new LearnedHops.Hop(7, 0, "n1", null, "w2", "n3", List.of(10L, 11L, 12L), 420.5,
            0.99, 1_700_000_000_000L);
        LearnedHops.Hop plain = new LearnedHops.Hop(7, 1, "w2", "n3", "n4", null, List.of(12L, 13L), 100,
            Double.NaN, 1_700_000_000_000L);
        LearnedHops.Hop unsaved = new LearnedHops.Hop(7, 2, "n4", null, "n-5", null, List.of(13L, -14L), 50,
            Double.NaN, 1_700_000_000_000L);
        assertFalse(unsaved.persistent());
        OsmCacheDb.storeLearnedHops(Map.of(7L, List.of(trusted, plain, unsaved),
            8L, List.of(new LearnedHops.Hop(8, 0, "n1", null, "n4", null, List.of(10L, 13L), 1, Double.NaN, 5L))));

        Map<Long, List<LearnedHops.Hop>> loaded = OsmCacheDb.loadLearnedHops();
        assertEquals(List.of(trusted, plain), loaded.get(7L));
        assertTrue(loaded.get(7L).get(0).trusted());
        assertTrue(Double.isNaN(loaded.get(7L).get(1).gpxShare()));
        assertEquals(1, loaded.get(8L).size());

        // a route that teaches nothing any more is forgotten
        OsmCacheDb.storeLearnedHops(Map.of(8L, List.of()));
        assertEquals(java.util.Set.of(7L), OsmCacheDb.loadLearnedHops().keySet());
        assertEquals(2, OsmCacheDb.query("v_learned_hop").rows().size());

        // a failing store rolls back instead of leaving the previous hops deleted
        Map<Long, List<LearnedHops.Hop>> failing = new java.util.LinkedHashMap<>();
        failing.put(7L, List.of());
        failing.put(9L, null);
        org.junit.jupiter.api.Assertions.assertThrows(NullPointerException.class,
            () -> OsmCacheDb.storeLearnedHops(failing));
        assertEquals(List.of(trusted, plain), OsmCacheDb.loadLearnedHops().get(7L));
    }
}
