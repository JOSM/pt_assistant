// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.time.Instant;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbBridge;

class OsmRouteBboxFetcherTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void resetDb() {
        OsmCacheDb.useDatabase(null);
    }

    @Test
    void queryIncludesPtRoutesMastersAndRoundedOutwardsBbox() {
        OsmCacheDb.BBox bbox = new OsmCacheDb.BBox(50.8000004, 4.6000009, 50.9000001, 4.8000002);
        String q = OsmRouteBboxFetcher.buildRoutesBboxQuery(bbox);
        // all modes that a feed can have: afterwards the box counts as downloaded for all of them
        assertTrue(q.contains("rel[\"type\"=\"route\"][\"route\"~\"^(bus|coach|trolleybus|share_taxi|tram|light_rail|"
            + "subway|train|monorail|ferry|funicular|aerialway)$\"]("), q);
        assertTrue(q.contains("rel(br.routes)[\"type\"=\"route_master\"]"));
        assertTrue(q.contains("50.800000,4.600000,50.900001,4.800001"));
        assertTrue(q.contains("out meta qt;"));
        // the box limits the routes only: a global [bbox] would drop the route_masters
        assertFalse(q.contains("[bbox:"), q);
        assertTrue(q.contains("](50.800000,4.600000,50.900001,4.800001)->.routes"), q);
        // the stops come along: routes are matched by their stops, and an empty cache has none
        assertTrue(q.contains("node(r.routes)"), q);
        assertTrue(q.contains("node(w.platforms)"), q);
    }

    @Test
    void recordsRouteBboxSnapshotLoadsRoutesWithStopsAndReconcilesGhosts() throws Exception {
        Assumptions.assumeTrue(DuckDbBridge.isAvailable(), "DuckDB JDBC not on test classpath");
        OsmCacheDb.useDatabase(tempDir.resolve("route_cache.duckdb"));

        DataSet ds = new DataSet();
        Node s1 = new Node(101, 1);
        s1.setCoor(new LatLon(50.85, 4.70));
        s1.put("highway", "bus_stop");
        s1.put("name", "Alpha");
        s1.put("ref:De_Lijn", "301001");
        ds.addPrimitive(s1);

        Relation keep = new Relation(201, 1);
        keep.put("type", "route");
        keep.put("route", "bus");
        keep.put("ref", "2");
        keep.put("operator", "De Lijn");
        keep.addMember(new RelationMember("platform", s1));
        ds.addPrimitive(keep);

        Relation ghost = new Relation(202, 1);
        ghost.put("type", "route");
        ghost.put("route", "bus");
        ghost.put("ref", "99");
        ghost.put("operator", "De Lijn");
        ghost.addMember(new RelationMember("platform", s1));
        ds.addPrimitive(ghost);

        OsmCacheDb.ingest(ds.allPrimitives());
        OsmCacheDb.BBox bbox = new OsmCacheDb.BBox(50.80, 4.65, 50.90, 4.75);
        assertNull(OsmCacheDb.latestCoveringRouteBboxFetch(bbox));

        List<OsmCacheDb.CachedRouteRow> before = OsmCacheDb.loadCachedRoutesInBbox(bbox);
        assertEquals(2, before.size());
        assertEquals(1, before.get(0).stopMembers().size());

        // both were stored just now: an answer from before that may lack them without their being gone
        assertEquals(0, OsmCacheDb.reconcileRoutesInBbox(bbox, List.of(new OsmCacheDb.ObjRef("r", 201)),
            Instant.now().minus(OsmCacheDb.OVERPASS_LAG), Set.of("bus")));
        assertEquals(2, OsmCacheDb.loadCachedRoutesInBbox(bbox).size());

        int removed = OsmCacheDb.reconcileRoutesInBbox(bbox, List.of(new OsmCacheDb.ObjRef("r", 201)),
            Instant.now().plusSeconds(1), Set.of("bus"));
        assertEquals(1, removed);
        OsmCacheDb.recordRouteBboxFetch(bbox, 1);

        OsmCacheDb.RouteBboxFetch snap = OsmCacheDb.latestCoveringRouteBboxFetch(
            new OsmCacheDb.BBox(50.82, 4.68, 50.88, 4.72));
        assertNotNull(snap);
        assertEquals(1, snap.routeCount());

        List<OsmCacheDb.CachedRouteRow> after = OsmCacheDb.loadCachedRoutesInBbox(bbox);
        assertEquals(1, after.size());
        assertEquals(201L, after.get(0).osmId());
        assertEquals(1, OsmCacheDb.collectRoutesByIds(List.of(201L)).size());
    }
}
