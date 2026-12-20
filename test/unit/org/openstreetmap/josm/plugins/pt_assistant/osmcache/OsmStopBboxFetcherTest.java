// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbBridge;

class OsmStopBboxFetcherTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void resetDb() {
        OsmCacheDb.useDatabase(null);
    }

    @Test
    void queryIncludesStopPositionsAndPlatformNodesAndWays() {
        OsmCacheDb.BBox bbox = new OsmCacheDb.BBox(50.8, 4.6, 50.9, 4.8);
        String q = OsmStopBboxFetcher.buildStopsBboxQuery(bbox);
        assertTrue(q.contains("node[\"public_transport\"=\"stop_position\"]"));
        assertTrue(q.contains("nw[\"public_transport\"=\"platform\"]"));
        assertTrue(q.contains("nw[\"highway\"=\"bus_stop\"]"));
        assertTrue(q.contains("node(w.stops)"));
        assertTrue(q.contains("50.800000,4.600000,50.900000,4.800000"));
    }

    @Test
    void splitsLargeBboxIntoGridTilesAndKeepsSmallBboxSingle() {
        OsmCacheDb.BBox small = new OsmCacheDb.BBox(50.8, 4.6, 50.9, 4.8);
        assertEquals(1, OsmStopBboxFetcher.splitTiles(small, 0.5).size());

        OsmCacheDb.BBox large = new OsmCacheDb.BBox(50.0, 4.0, 51.2, 5.1);
        List<OsmCacheDb.BBox> tiles = OsmStopBboxFetcher.splitTiles(large, 0.5);
        assertEquals(9, tiles.size()); // 3 x 3
        assertTrue(OsmStopBboxFetcher.estimateAreaKm2(small) > 50.0);
    }

    @Test
    void recordsBboxSnapshotAndReconcilesRemovedStopsInCache() throws Exception {
        Assumptions.assumeTrue(DuckDbBridge.isAvailable(), "DuckDB JDBC not on test classpath");
        OsmCacheDb.useDatabase(tempDir.resolve("test_cache.duckdb"));

        DataSet ds = new DataSet();
        Node keep = new Node(1001, 1);
        keep.setCoor(new LatLon(50.85, 4.70));
        keep.put("highway", "bus_stop");
        keep.put("name", "Keep Me");
        ds.addPrimitive(keep);

        Node ghost = new Node(1002, 1);
        ghost.setCoor(new LatLon(50.86, 4.71));
        ghost.put("highway", "bus_stop");
        ghost.put("name", "Deleted On Server");
        ds.addPrimitive(ghost);

        OsmCacheDb.ingest(ds.allPrimitives());
        OsmCacheDb.BBox bbox = new OsmCacheDb.BBox(50.80, 4.65, 50.90, 4.75);
        assertNull(OsmCacheDb.latestCoveringStopBboxFetch(bbox));

        int removed = OsmCacheDb.reconcileStopsInBbox(bbox, List.of(new OsmCacheDb.ObjRef("n", 1001)));
        assertEquals(1, removed);
        OsmCacheDb.recordStopBboxFetch(bbox, 1);

        OsmCacheDb.StopBboxFetch snap = OsmCacheDb.latestCoveringStopBboxFetch(
            new OsmCacheDb.BBox(50.82, 4.68, 50.88, 4.72));
        assertNotNull(snap);
        assertEquals(1, snap.stopCount());

        List<OsmCacheDb.CachedStopRow> remaining = OsmCacheDb.loadCachedStopsInBbox(bbox);
        assertEquals(1, remaining.size());
        assertEquals(1001L, remaining.get(0).osmId());
    }
}
