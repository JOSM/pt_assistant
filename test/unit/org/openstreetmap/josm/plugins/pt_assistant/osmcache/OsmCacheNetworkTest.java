// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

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
    private static Way w(DataSet ds, long id, Node... nodes) {
        return way(ds, id, nodes);
    }

    private static Relation plainRoute(DataSet ds, long id, String ref, Way... ways) {
        Relation r = new Relation(id, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("ref", ref);
        for (Way x : ways) {
            r.addMember(new RelationMember("", x));
        }
        ds.addPrimitive(r);
        return r;
    }

    /** Line 1 runs w01 w12 w23 w34; line 2 comes from b, shares w12 w23 and turns off at n3: 5 segments. */
    @Test
    void bundleSegmentsAndSharedStreet() throws Exception {
        DataSet ds = new DataSet();
        Node n0 = node(ds, 1, 0);
        Node n1 = node(ds, 2, 0.001);
        Node n2 = node(ds, 3, 0.002);
        Node n3 = node(ds, 4, 0.003);
        Node n4 = node(ds, 5, 0.004);
        Node b = node(ds, 6, 0.0005);
        Node c = node(ds, 7, 0.0031);
        Way w01 = w(ds, 100, n0, n1);
        Way w12 = w(ds, 101, n1, n2);
        Way w23 = w(ds, 102, n2, n3);
        Way w34 = w(ds, 103, n3, n4);
        Way wb1 = w(ds, 104, b, n1);
        Way w3c = w(ds, 105, n3, c);
        plainRoute(ds, 10, "1", w01, w12, w23, w34);
        plainRoute(ds, 11, "2", wb1, w12, w23, w3c);
        OsmCacheDb.ingest(ds.allPrimitives());

        assertEquals(PtNetwork.build(ds.getRelations()).segments().size(),
            Integer.parseInt(rows("SELECT count(*) FROM v_bundle_segment").get(0).get(0)));
        assertEquals(5, Integer.parseInt(rows("SELECT count(*) FROM v_bundle_segment").get(0).get(0)));
        // the shared stretch: two ways, both lines, about 140 m (two times 0.001 degrees of longitude)
        List<String> shared = rows("SELECT line_refs, lines, routes, ways, length_m, first_way_id, last_way_id "
            + "FROM v_bundle_segment WHERE lines = 2").get(0);
        assertEquals(List.of("1, 2", "2", "2", "2"), shared.subList(0, 4));
        assertEquals(140, Double.parseDouble(shared.get(4)), 2);
        assertEquals(List.of("101", "102"), shared.subList(5, 7));

        List<String> pair = rows("SELECT line, other_line, shared_ways, shared_m, pct_of_line FROM v_line_shared")
            .get(0);
        assertEquals(List.of("1", "2", "2"), pair.subList(0, 3));
        assertEquals(140, Double.parseDouble(pair.get(3)), 2);
        assertEquals(50, Double.parseDouble(pair.get(4)), 1);
    }

    /** Test files whose routes have all their ways loaded (map_spoon.osm, a cut-out, has none). */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"map4.osm", "rdb1_before.osm"})
    void realNetworkGivesTheModelsSegments(String file) throws Exception {
        DataSet real;
        try (java.io.InputStream in = new java.io.FileInputStream("test/data/" + file)) {
            real = OsmReader.parseDataSet(in, null);
        }
        real.allPrimitives().forEach(p -> p.setModified(false));
        OsmCacheDb.ingest(real.allPrimitives());
        List<Relation> stored = new java.util.ArrayList<>();
        for (List<String> row : rows("SELECT relation_id FROM osm_trip_meta")) {
            stored.add((Relation) real.getPrimitiveById(Long.parseLong(row.get(0)),
                org.openstreetmap.josm.data.osm.OsmPrimitiveType.RELATION));
        }
        assertTrue(stored.size() >= 10, "routes with a stored path: " + stored.size());
        PtNetwork net = PtNetwork.build(stored);
        assertEquals(net.segments().size(),
            Integer.parseInt(rows("SELECT count(*) FROM v_bundle_segment").get(0).get(0)));
        // the cached network map draws every way as the spider view does: same lines in the same lanes, same side
        org.openstreetmap.josm.plugins.pt_assistant.network.CorridorView view =
            org.openstreetmap.josm.plugins.pt_assistant.network.CorridorView.of(net);
        CachedNetworkLayer.Loaded cached = CachedNetworkLayer.query(
            new org.openstreetmap.josm.data.Bounds(-90, -180, 90, 180));
        assertEquals(view.all().size(), cached.ways().size());
        int mismatched = 0;
        for (CachedNetwork.CachedWay w : cached.ways()) {
            Way way = (Way) real.getPrimitiveById(w.wayId(), org.openstreetmap.josm.data.osm.OsmPrimitiveType.WAY);
            org.openstreetmap.josm.plugins.pt_assistant.network.CorridorView.WayLanes live = view.lanes(way);
            assertEquals(live.lines().stream().map(l -> l.key()).toList(),
                w.lines().stream().map(CachedNetwork.CachedLine::key).toList(), "lanes of way " + w.wayId());
            if (live.reversed() != w.reversed()) {
                mismatched++;
            }
        }
        assertEquals(0, mismatched, "ways drawn the other way round than in the spider view");
        System.out.println(file + ": " + stored.size() + " routes, " + net.segments().size() + " segments, "
            + rows("SELECT count(*) FROM v_line_shared").get(0).get(0) + " pairs of lines sharing street");
    }
    private static Map<String, String> row(String view, String where) throws Exception {
        OsmCacheDb.Table t = OsmCacheDb.select("SELECT * FROM " + view + " WHERE " + where);
        assertEquals(1, t.rows().size(), view + " where " + where + ": " + t.rows());
        Map<String, String> m = new java.util.LinkedHashMap<>();
        for (int i = 0; i < t.columns().size(); i++) {
            m.put(t.columns().get(i), t.rows().get(0).get(i));
        }
        return m;
    }

    /**
     * GTFS route R1 calls at s1 s2 s3, R2 at s1 s2. In OSM, route 1 (R1) skips s2: s1 -> s3; route 2 (R2) runs
     * s1 -> s2.
     */
    @Test
    void hopsAreComparedWithGtfs() throws Exception {
        OsmCacheDb.syncGtfsStops("feed", "SELECT * FROM (VALUES ('s1', 'One', 51.0, 4.0, 's1'), "
            + "('s2', 'Two', 51.0, 4.001, 's2'), ('s3', 'Three', 51.0, 4.002, 's3')) "
            + "t(stop_id, stop_name, lat, lon, stop_ref)", List.of("ref:De_Lijn"));
        OsmCacheDb.syncGtfsVariants("feed", List.of(
            new org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant("R1",
                List.of("s1", "s2", "s3"), 10, "sh1", "Three"),
            new org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant("R2",
                List.of("s1", "s2"), 5, "sh2", "Two")));

        DataSet ds = new DataSet();
        Node n0 = node(ds, 1, 0, "public_transport", "stop_position", "bus", "yes", "name", "One", "ref:De_Lijn", "s1");
        Node n1 = node(ds, 2, 0.001, "public_transport", "stop_position", "bus", "yes", "name", "Two",
            "ref:De_Lijn", "s2");
        Node n2 = node(ds, 3, 0.002, "public_transport", "stop_position", "bus", "yes", "name", "Three",
            "ref:De_Lijn", "s3");
        Way w01 = w(ds, 100, n0, n1);
        Way w12 = w(ds, 101, n1, n2);
        Relation one = plainRoute(ds, 10, "1", w01, w12);
        one.put("gtfs:route_id", "R1");
        one.setMembers(prepend(one, new RelationMember("stop", n0), new RelationMember("stop", n2)));
        Relation two = plainRoute(ds, 11, "2", w01);
        two.put("gtfs:route_id", "R2");
        two.setMembers(prepend(two, new RelationMember("stop", n0), new RelationMember("stop", n1)));
        OsmCacheDb.ingest(ds.allPrimitives());

        List<List<String>> missing = rows("SELECT from_stop_id, to_stop_id, run_by_osm_lines "
            + "FROM v_gtfs_hop_not_in_osm ORDER BY from_stop_id");
        assertEquals(2, missing.size(), missing.toString());
        assertEquals(List.of("s1", "s2", "2"), missing.get(0));
        assertEquals(List.of("s2", "s3", ""), missing.get(1));

        Map<String, String> extra = row("v_osm_hop_not_in_gtfs", "true");
        assertEquals("10", extra.get("relation_id"));
        assertEquals("s1", extra.get("from_stop_id"));
        assertEquals("s3", extra.get("to_stop_id"));
        assertEquals(140, Double.parseDouble(extra.get("length_m")), 2);

        Map<String, String> health = row("v_route_health", "relation_id = 10");
        assertEquals("2", health.get("stops"));
        assertEquals("0", health.get("unplaced"));
        assertEquals("0", health.get("gaps"));
        assertEquals("1", health.get("missing"));
        assertEquals("1", health.get("hops_not_in_gtfs"));
        assertEquals("3", health.get("gtfs_stops"));
        assertEquals("0", row("v_route_health", "relation_id = 11").get("problems"));
    }

    private static List<RelationMember> prepend(Relation r, RelationMember... stops) {
        List<RelationMember> out = new java.util.ArrayList<>(List.of(stops));
        out.addAll(r.getMembers());
        return out;
    }
}
