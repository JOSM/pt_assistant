// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.time.Instant;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbBridge;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameConverter;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopChangeAnalyzer;
import org.openstreetmap.josm.plugins.pt_assistant.utils.OverpassStatus;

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
        // the box limits the stops only: a global [bbox] would drop the nodes outside it of a platform on its edge
        assertFalse(q.contains("[bbox:"), q);
        assertTrue(q.contains("nw[\"highway\"=\"platform\"](50.800000,4.600000,50.900000,4.800000);"), q);
    }

    @Test
    void queryCoversTheWholeBoxInOneRequestAndTheClientWaitsForIt() {
        OsmCacheDb.BBox bbox = new OsmCacheDb.BBox(50.8000006, 4.0, 51.5, 5.9000004);
        String q = OsmStopBboxFetcher.buildStopsBboxQuery(bbox);
        // rounded outwards: a stop on the edge is inside the query
        assertTrue(q.contains("(50.800000,4.000000,51.500000,5.900001)"), q);
        // values that are exact at 6 decimals stay as they are
        assertTrue(OsmStopBboxFetcher.buildStopsBboxQuery(new OsmCacheDb.BBox(50.9, 4.3, 50.9, 4.3))
            .contains("(50.900000,4.300000,50.900000,4.300000)"));
        assertEquals(OsmStopBboxFetcher.QUERY_TIMEOUT_SECONDS, OsmCacheUpdater.queryTimeoutSeconds(q));
        assertEquals(0, OsmCacheUpdater.queryTimeoutSeconds("[out:xml];node(1);out;"));
        assertTrue(OsmStopBboxFetcher.estimateAreaKm2(bbox) > 10_000.0);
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

        // both were stored just now: an answer from before that may lack them without their being gone
        assertEquals(0, OsmCacheDb.reconcileStopsInBbox(bbox, List.of(new OsmCacheDb.ObjRef("n", 1001)),
            Instant.now().minus(OsmCacheDb.OVERPASS_LAG)));
        assertEquals(2, OsmCacheDb.loadCachedStopsInBbox(bbox).size());

        int removed = OsmCacheDb.reconcileStopsInBbox(bbox, List.of(new OsmCacheDb.ObjRef("n", 1001)),
            Instant.now().plusSeconds(1));
        assertEquals(1, removed);
        // an open file from before does not bring the deleted stop back
        assertEquals(1, OsmCacheDb.ingest(ds.allPrimitives()).stops());
        assertEquals(1, OsmCacheDb.loadCachedStopsInBbox(bbox).size());
        OsmCacheDb.recordStopBboxFetch(bbox, 1);

        OsmCacheDb.StopBboxFetch snap = OsmCacheDb.latestCoveringStopBboxFetch(
            new OsmCacheDb.BBox(50.82, 4.68, 50.88, 4.72));
        assertNotNull(snap);
        assertEquals(1, snap.stopCount());

        List<OsmCacheDb.CachedStopRow> remaining = OsmCacheDb.loadCachedStopsInBbox(bbox);
        assertEquals(1, remaining.size());
        assertEquals(1001L, remaining.get(0).osmId());
    }

    @Test
    void gtfsStopJustOutsideTheBoxIsFoundAndMetadataFollowsTheProfile() throws Exception {
        Assumptions.assumeTrue(DuckDbBridge.isAvailable(), "DuckDB JDBC not on test classpath");
        OsmCacheDb.useDatabase(tempDir.resolve("test_cache.duckdb"));
        GtfsOperatorProfile dl = new GtfsOperatorProfile(
            "be-delijn", "De Lijn", "gr:delijn:", "De Lijn", "ref:De_Lijn",
            List.of("ref:De_Lijn", "gtfs:stop_id", "ref"),
            null, Map.of(), GtfsNameConverter.IDENTITY,
            50.0, "route_ref:De_Lijn", Map.of("highway", "bus_stop"), "");

        // OSM stop 50 m inside the north edge of the box, its GTFS stop 50 m outside
        OsmCacheDb.BBox bbox = new OsmCacheDb.BBox(50.80, 4.65, 50.90, 4.75);
        DataSet ds = new DataSet();
        Node stop = new Node(2001, 1);
        stop.setCoor(new LatLon(50.89955, 4.70));
        stop.put("highway", "bus_stop");
        stop.put("name", "Rand");
        stop.put("ref:De_Lijn", "301001");
        ds.addPrimitive(stop);
        OsmCacheDb.ingest(ds.allPrimitives());
        OsmCacheDb.syncGtfsStops("feed", "SELECT 'dl:301001', 'Rand', 50.90045, 4.70, '301001'",
            List.of("ref:De_Lijn"));

        String key = GtfsStopChangeAnalyzer.metaProfileKey(dl);
        OsmCacheDb.BBox searchBox = GtfsStopChangeAnalyzer.gtfsSearchBox(bbox);
        assertEquals(List.of("dl:301001"), OsmCacheDb.gtfsStopIdsNeedingMetaInBbox("feed", key, searchBox));
        OsmCacheDb.upsertGtfsStopMeta("feed", key, List.of(
            new OsmCacheDb.GtfsStopMetaRow("dl:301001", "Rand", "", 12, 90.0, "", "")));

        GtfsStopChangeAnalyzer.AnalysisResult res = GtfsStopChangeAnalyzer.analyzeFromCache("feed", dl, bbox);
        assertTrue(res.rows().isEmpty(), res.rows().toString());

        // after editing the profile the metadata is looked up under a new key and computed again
        GtfsOperatorProfile edited = dl.withStopOperatorNameKey("name:Other");
        String newKey = GtfsStopChangeAnalyzer.metaProfileKey(edited);
        List<OsmCacheDb.GtfsStopRow> rows = OsmCacheDb.loadGtfsStopsInBbox("feed", newKey, searchBox);
        assertEquals(1, rows.size());
        assertFalse(rows.get(0).hasMeta());
        assertEquals(OsmCacheDb.TRIPS_UNKNOWN, rows.get(0).tripCount());
        assertEquals(List.of("dl:301001"), OsmCacheDb.gtfsStopIdsNeedingMetaInBbox("feed", newKey, searchBox));
    }

    @Test
    void aSampleThatFailsLeavesOverpassUsable() throws Exception {
        OsmCacheDb.BBox box = new OsmCacheDb.BBox(10.0, 20.0, 10.04, 20.04);
        assertTrue(OsmStopBboxFetcher.downloadSample(box, q -> {
            throw new OsmCacheUpdater.HttpStatusException(502, "Bad Gateway");
        }));
        assertFalse(OsmStopBboxFetcher.downloadSample(box, q -> {
            throw new java.io.IOException("offline");
        }));
        assertTrue(OverpassStatus.usable());
    }
}
