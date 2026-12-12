// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.io.OsmReader;
import org.openstreetmap.josm.plugins.pt_assistant.TestFiles;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.spi.preferences.Config;

class OsmCacheNetworkTest {

    @TempDir
    Path tempDir;

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    @BeforeEach
    void freshCache() {
        OsmCacheDb.useDatabase(tempDir.resolve("osm_cache.duckdb"));
    }

    private static Node node(DataSet ds, long id, double lon, String... tags) {
        Node n = new Node(id, 1);
        n.setCoor(new LatLon(51.0, 4.0 + lon));
        for (int i = 0; i < tags.length; i += 2) {
            n.put(tags[i], tags[i + 1]);
        }
        ds.addPrimitive(n);
        return n;
    }

    private static Way way(DataSet ds, long id, Node... nodes) {
        Way w = new Way(id, 1);
        w.setNodes(List.of(nodes));
        w.put("highway", "primary");
        ds.addPrimitive(w);
        return w;
    }

    /**
     * a - b - c - d, the middle way drawn backwards and oneway (so the route runs against it); a stop position at a,
     * a stop inside the last way, and a platform far away that cannot be placed.
     */
    private static Relation route(DataSet ds, int version) {
        Node a = node(ds, 1, 0, "public_transport", "stop_position", "bus", "yes", "name", "Start");
        Node b = node(ds, 2, 0.001);
        Node c = node(ds, 3, 0.002);
        Node m = node(ds, 4, 0.0025, "public_transport", "stop_position", "bus", "yes", "name", "Middle");
        Node d = node(ds, 5, 0.003);
        Node far = new Node(6, 1);
        far.setCoor(new LatLon(51.01, 4.0));
        far.put("highway", "bus_stop");
        far.put("public_transport", "platform");
        far.put("name", "Far");
        ds.addPrimitive(far);
        Way ab = way(ds, 100, a, b);
        Way cb = way(ds, 101, c, b);
        cb.put("oneway", "yes");
        Way cd = way(ds, 102, c, m, d);
        Relation r = new Relation(10, version);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("ref", "538");
        r.addMember(new RelationMember("stop", a));
        r.addMember(new RelationMember("platform", far));
        r.addMember(new RelationMember("stop", m));
        r.addMember(new RelationMember("", ab));
        r.addMember(new RelationMember("", cb));
        r.addMember(new RelationMember("", cd));
        ds.addPrimitive(r);
        return r;
    }

    private static List<List<String>> rows(String sql) throws Exception {
        return OsmCacheDb.select(sql).rows();
    }

    @Test
    void tripIsSnappedAndStored() throws Exception {
        DataSet ds = new DataSet();
        Relation r = route(ds, 3);
        TripSnap snap = TripSnap.of(r);
        assertNotNull(snap);
        assertEquals(3, snap.ways().size());
        assertTrue(snap.ways().get(1).againstOneway());
        assertEquals(3, snap.stops().size());
        assertTrue(!snap.stops().get(1).placed());
        assertEquals(1, snap.legs().size());
        // a at 0, m at 0.0025 degrees of longitude: ~175 m at 51 degrees north
        assertEquals(175, snap.legs().get(0).lengthMetres(), 5);

        OsmCacheDb.ingest(ds.allPrimitives());
        assertEquals(List.of(List.of("0", "100", "true", "false"), List.of("1", "101", "false", "true"),
            List.of("2", "102", "true", "false")),
            rows("SELECT seq, way_id, forward, against_oneway FROM osm_trip_way ORDER BY seq"));
        assertEquals(List.of(List.of("0", "0"), List.of("1", "-1"), List.of("2", "2")),
            rows("SELECT pos, way_seq FROM osm_trip_stop ORDER BY pos"));
        assertEquals(List.of(List.of("0", "2", "false")), rows("SELECT from_pos, to_pos, gap FROM osm_trip_leg"));
        assertEquals("3", rows("SELECT count(*) FROM osm_path_way").get(0).get(0));
    }

    @Test
    void copyWithoutWaysKeepsTheTripAndANewVersionDropsIt() throws Exception {
        DataSet full = new DataSet();
        route(full, 3);
        OsmCacheDb.ingest(full.allPrimitives());

        // the same version, ways not loaded
        DataSet bare = new DataSet();
        Relation r = new Relation(10, 3);
        r.put("type", "route");
        r.put("route", "bus");
        Way w = new Way(100);
        bare.addPrimitive(w);
        r.addMember(new RelationMember("", w));
        bare.addPrimitive(r);
        assertNull(TripSnap.of(r));
        OsmCacheDb.ingest(bare.allPrimitives());
        assertEquals("3", rows("SELECT count(*) FROM osm_trip_way").get(0).get(0));

        // a newer version without ways: the stored trip is outdated
        Relation r4 = new Relation(10, 4);
        r4.put("type", "route");
        r4.put("route", "bus");
        DataSet newer = new DataSet();
        Way w4 = new Way(100);
        newer.addPrimitive(w4);
        r4.addMember(new RelationMember("", w4));
        newer.addPrimitive(r4);
        OsmCacheDb.ingest(newer.allPrimitives());
        assertEquals("0", rows("SELECT count(*) FROM osm_trip_way").get(0).get(0));
        assertEquals("0", rows("SELECT count(*) FROM osm_path_way").get(0).get(0));
    }

    @Test
    void removingTheRouteRemovesItsTrip() throws Exception {
        DataSet ds = new DataSet();
        Relation r = route(ds, 3);
        OsmCacheDb.ingest(ds.allPrimitives());
        OsmCacheDb.remove(List.of(r));
        assertEquals("0", rows("SELECT count(*) FROM osm_trip_meta").get(0).get(0));
        assertEquals("0", rows("SELECT count(*) FROM osm_trip_stop").get(0).get(0));
        assertEquals("0", rows("SELECT count(*) FROM osm_path_way").get(0).get(0));
    }

    @Test
    void realRouteMatchesTheModel() throws Exception {
        DataSet real = OsmReader.parseDataSet(TestFiles.DL286_AFTER(), null);
        // the file has the route as edited locally; the cache only stores server state
        real.allPrimitives().forEach(p -> p.setModified(false));
        OsmCacheDb.ingest(real.allPrimitives());
        PtNetwork net = PtNetwork.build(real.getRelations());
        Trip trip = net.trips().get(0);
        long id = trip.relation().getUniqueId();
        assertEquals(String.valueOf(trip.ways().size()),
            rows("SELECT count(*) FROM osm_trip_way WHERE relation_id = " + id).get(0).get(0));
        assertEquals(String.valueOf(trip.visits().size()),
            rows("SELECT count(*) FROM osm_trip_stop WHERE relation_id = " + id).get(0).get(0));
        assertEquals(String.valueOf(trip.legs().size()),
            rows("SELECT count(*) FROM osm_trip_leg WHERE relation_id = " + id).get(0).get(0));
        double total = Double.parseDouble(rows("SELECT sum(length_m) FROM osm_trip_leg WHERE relation_id = " + id)
            .get(0).get(0));
        assertTrue(total > 1000, "legs add up to " + total + " m");
    }
}
