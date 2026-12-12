// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.spi.preferences.Config;

/** Two processes (two JOSM instances) using the same cache file take turns. */
class OsmCacheSharingTest {

    @TempDir
    Path tempDir;

    private Path db;
    private Process other;
    private long savedWait;

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
    }

    @BeforeEach
    void setUp() throws Exception {
        db = tempDir.resolve("osm_cache.duckdb");
        OsmCacheDb.useDatabase(db);
        // create the schema while nobody else holds the file
        OsmCacheDb.setFeedStopKeys("f", List.of("gtfs:stop_id"));
        savedWait = OsmCacheDb.lockWaitMillis;
    }

    @AfterEach
    void tearDown() throws Exception {
        OsmCacheDb.lockWaitMillis = savedWait;
        if (other != null) {
            other.destroyForcibly().waitFor();
        }
    }

    /** Starts another JVM that holds the cache file for {@code millis} and waits until it has it. */
    private void holdInOtherProcess(long millis) throws Exception {
        String java = ProcessHandle.current().info().command().orElse("java");
        other = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), LockHolder.class.getName(),
            db.toString(), String.valueOf(millis)).redirectErrorStream(true).start();
        BufferedReader out = new BufferedReader(new InputStreamReader(other.getInputStream(), StandardCharsets.UTF_8));
        String line;
        while ((line = out.readLine()) != null && !"locked".equals(line.trim())) {
            // skip JVM warnings
        }
        assertEquals("locked", line == null ? null : line.trim(), "the other process could not lock the file");
    }

    @Test
    void waitsForTheOtherInstance() throws Exception {
        OsmCacheDb.lockWaitMillis = 30_000;
        holdInOtherProcess(1500);
        long start = System.currentTimeMillis();
        OsmCacheDb.setFeedStopKeys("f", List.of("ref:De_Lijn", "gtfs:stop_id"));
        long waited = System.currentTimeMillis() - start;
        assertTrue(waited >= 500, "should have waited for the other process, waited " + waited + " ms");
        assertEquals(0, other.waitFor());
    }

    @Test
    void givesUpWithAClearMessage() throws Exception {
        OsmCacheDb.lockWaitMillis = 300;
        holdInOtherProcess(10_000);
        SQLException e = assertThrows(SQLException.class,
            () -> OsmCacheDb.setFeedStopKeys("f", List.of("gtfs:stop_id")));
        assertTrue(e.getMessage().contains("another JOSM instance"), e.getMessage());
    }
}
