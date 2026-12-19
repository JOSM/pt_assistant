// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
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
import org.openstreetmap.josm.spi.preferences.Config;

/**
 * The way(s) next to a stop and its stop_position.
 *
 * <pre>
 *        P (platform)
 *   a ---------------- j ---------------- b     road A = a-j, road B = j-b (one street, split at j)
 * </pre>
 */
class StopAdjacencyTest {
    private DataSet ds;
    private long nextId = 100;

    @TempDir
    Path tempDir;

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    private Node node(double lat, double lon, String... tags) {
        Node n = new Node(nextId++, 1);
        n.setCoor(new LatLon(lat, lon));
        for (int i = 0; i < tags.length; i += 2) {
            n.put(tags[i], tags[i + 1]);
        }
        ds.addPrimitive(n);
        return n;
    }

    private Way way(String key, String value, Node... nodes) {
        Way w = new Way(nextId++, 1);
        w.setNodes(List.of(nodes));
        w.put(key, value);
        ds.addPrimitive(w);
        return w;
    }

    private Node platform(double lat, double lon, String... more) {
        Node p = node(lat, lon, "highway", "bus_stop", "public_transport", "platform");
        for (int i = 0; i < more.length; i += 2) {
            p.put(more[i], more[i + 1]);
        }
        return p;
    }

    /** A street split at j, with a footway right next to it. */
    private Way[] street() {
        ds = new DataSet();
        Node a = node(51.0, 3.999);
        Node j = node(51.0, 4.0);
        Node b = node(51.0, 4.001);
        Way roadA = way("highway", "residential", a, j);
        Way roadB = way("highway", "residential", j, b);
        way("highway", "footway", node(51.00003, 3.999), node(51.00003, 4.001));
        return new Way[] {roadA, roadB};
    }

    @Test
    void theNearestRoadNotTheFootway() {
        Way[] s = street();
        Node p = platform(51.00006, 3.9995);
        StopAdjacency.Result r = StopAdjacency.of(p);
        assertEquals(List.of(s[0]), r.chosen(), "only road A: the stop is far from where the street is split");
        assertNull(r.stopPosition());
        assertTrue(r.candidates().stream().noneMatch(c -> c.way().hasTag("highway", "footway")));
    }

    @Test
    void bothWaysWhereTheStreetIsSplitAtTheStop() {
        Way[] s = street();
        Node p = platform(51.00006, 4.00002);
        StopAdjacency.Result r = StopAdjacency.of(p);
        // north of a west-east street: traffic keeping right passes it going west, from road B onto road A
        assertEquals(List.of(s[1], s[0]), r.chosen(), "arrival first, then departure");
        assertSame(s[1], r.arrive());
        assertSame(s[0], r.depart());
        assertEquals(StopAdjacency.SOURCE_DIRECTION, r.waysFrom());
    }

    @Test
    void theOppositePlatformGetsThemTheOtherWayRound() {
        Way[] s = street();
        StopAdjacency.Result r = StopAdjacency.of(platform(50.99994, 3.99998));
        assertSame(s[0], r.arrive());
        assertSame(s[1], r.depart());
    }

    @Test
    void aOnewayStreetDecidesEvenWithThePlatformOnTheLeft() {
        Way[] s = street();
        s[0].put("oneway", "yes");
        s[1].put("oneway", "yes");
        StopAdjacency.Result r = StopAdjacency.of(platform(51.00006, 4.00002));
        assertSame(s[0], r.arrive(), "west to east, whatever side the platform is on");
        assertSame(s[1], r.depart());
        assertEquals(StopAdjacency.SOURCE_DIRECTION, r.waysFrom());
    }

    @Test
    void splitOnewayTrafficUsesOtherWaysForTheOppositePlatform() {
        ds = new DataSet();
        // northern carriageway westbound, southern carriageway eastbound, both split near the stops
        Node nj = node(51.0001, 4.0);
        Way northB = way("highway", "primary", node(51.0001, 4.001), nj);
        Way northA = way("highway", "primary", nj, node(51.0001, 3.999));
        Node sj = node(50.9999, 4.0);
        Way southA = way("highway", "primary", node(50.9999, 3.999), sj);
        Way southB = way("highway", "primary", sj, node(50.9999, 4.001));
        for (Way w : List.of(northA, northB, southA, southB)) {
            w.put("oneway", "yes");
        }
        StopAdjacency.Result north = StopAdjacency.of(platform(51.00016, 4.00002));
        assertSame(northB, north.arrive());
        assertSame(northA, north.depart());
        StopAdjacency.Result south = StopAdjacency.of(platform(50.99984, 3.99998));
        assertSame(southA, south.arrive());
        assertSame(southB, south.depart());
    }

    /** A side street C joins at the stop_position j; the street is split there too. */
    private Way[] junction() {
        Way[] s = street();
        Node j = s[0].lastNode();
        j.put("public_transport", "stop_position");
        j.put("bus", "yes");
        Way c = way("highway", "residential", j, node(51.001, 4.0));
        return new Way[] {s[0], s[1], c};
    }

    @Test
    void atAJunctionTheRoutesServingTheStopDecide() {
        Way[] s = junction();
        Node p = platform(50.99994, 4.00003);
        Relation route = new Relation(nextId++, 1);
        route.put("type", "route");
        route.put("route", "bus");
        route.addMember(new RelationMember("platform", p));
        // comes down the side street and turns east
        route.addMember(new RelationMember("", s[2]));
        route.addMember(new RelationMember("", s[1]));
        ds.addPrimitive(route);
        StopAdjacency.Result r = StopAdjacency.of(p);
        assertSame(s[2], r.arrive());
        assertSame(s[1], r.depart());
        assertEquals(List.of(s[2], s[1]), r.chosen());
        assertEquals(StopAdjacency.SOURCE_ROUTES, r.waysFrom());
    }

    /** Routes that end at the stop arrive on a way; they must not make it the way a route departs on. */
    @Test
    void routesEndingAndStartingAtTheStopEachTellOnlyTheirOwnWay() {
        Way[] s = junction();
        Node p = platform(50.99994, 4.00003);
        Way before = way("highway", "residential", node(51.0, 3.998), s[0].firstNode());
        Way after = way("highway", "residential", s[1].lastNode(), node(51.0, 4.002));
        for (int k = 0; k < 2; k++) { // two routes end at the stop, arriving on s[0]
            Relation ending = new Relation(nextId++, 1);
            ending.put("type", "route");
            ending.put("route", "bus");
            ending.addMember(new RelationMember("platform", p));
            ending.addMember(new RelationMember("", before));
            ending.addMember(new RelationMember("", s[0]));
            ds.addPrimitive(ending);
        }
        Relation starting = new Relation(nextId++, 1);
        starting.put("type", "route");
        starting.put("route", "bus");
        starting.addMember(new RelationMember("platform", p));
        starting.addMember(new RelationMember("", s[1]));
        starting.addMember(new RelationMember("", after));
        ds.addPrimitive(starting);
        StopAdjacency.Result r = StopAdjacency.of(p);
        assertSame(s[0], r.arrive());
        assertSame(s[1], r.depart(), "a route that begins here departs on the way it begins on");
    }

    @Test
    void atAJunctionWithoutRoutesStraightOnAlongTheTrafficSide() {
        Way[] s = junction();
        StopAdjacency.Result r = StopAdjacency.of(platform(50.99994, 4.00003));
        assertSame(s[0], r.arrive(), "south of the street: eastbound, straight on, not from the side street");
        assertSame(s[1], r.depart());
        assertEquals(List.of(s[0], s[1]), r.chosen());
    }

    @Test
    void railWithoutRoutesTakesTheStraightestPairWithoutDirection() {
        ds = new DataSet();
        Node j = node(51.0, 4.0);
        Way t1 = way("railway", "tram", node(51.0, 3.999), j);
        Way t2 = way("railway", "tram", j, node(51.0, 4.001));
        way("railway", "tram", j, node(51.001, 4.0));
        StopAdjacency.Result r = StopAdjacency.of(node(51.00003, 4.00002, "railway", "tram_stop",
            "public_transport", "platform"));
        assertEquals(java.util.Set.of(t1, t2), java.util.Set.copyOf(r.chosen()));
        assertNull(r.arrive());
        assertEquals(StopAdjacency.SOURCE_STRAIGHTEST, r.waysFrom());
    }

    @Test
    void theStopPositionOfTheStopAreaDecides() {
        Way[] s = street();
        Node a = s[0].firstNode();
        Node j = s[0].lastNode();
        Node position = node(51.0, 3.9997, "public_transport", "stop_position", "bus", "yes");
        s[0].setNodes(List.of(a, position, j));
        Node p = platform(51.00008, 3.9997);
        Relation area = new Relation(nextId++, 1);
        area.put("type", "public_transport");
        area.put("public_transport", "stop_area");
        area.addMember(new RelationMember("platform", p));
        area.addMember(new RelationMember("stop", position));
        ds.addPrimitive(area);

        StopAdjacency.Result r = StopAdjacency.of(p);
        assertSame(position, r.stopPosition());
        assertTrue(r.inStopArea());
        assertEquals(List.of(s[0]), r.chosen());
        assertSame(s[0], r.arrive(), "one way through the stop_position: arrival and departure");
        assertSame(s[0], r.depart());
        assertEquals(StopAdjacency.SOURCE_SINGLE, r.waysFrom());
        assertEquals(8.9, r.stopPositionMetres(), 0.5);
    }

    @Test
    void aNearbyStopPositionOutsideAStopArea() {
        Way[] s = street();
        Node b = s[1].lastNode();
        Node position = node(51.0, 4.0006, "public_transport", "stop_position", "bus", "yes");
        s[1].setNodes(List.of(s[1].firstNode(), position, b));
        // a tram stop_position, nearer, is not for this bus stop
        node(51.00004, 4.0006, "public_transport", "stop_position", "tram", "yes");
        Node p = platform(51.00005, 4.0006);

        StopAdjacency.Result r = StopAdjacency.of(p);
        assertSame(position, r.stopPosition());
        assertFalse(r.inStopArea());
        assertEquals(List.of(s[1]), r.chosen());
    }

    @Test
    void aTramStopTakesTheTrackNotTheRoad() {
        street();
        Way track = way("railway", "tram", node(51.0001, 3.999), node(51.0001, 4.001));
        Node stop = node(51.00013, 4.0003, "railway", "tram_stop", "public_transport", "platform");
        assertEquals(List.of(track), StopAdjacency.of(stop).chosen());
    }

    @Test
    void aStopWithNothingSuitableNearby() {
        street();
        Node p = platform(51.001, 4.0);
        StopAdjacency.Result r = StopAdjacency.of(p);
        assertTrue(r.chosen().isEmpty());
        assertTrue(r.candidates().isEmpty());
        assertEquals(StopAdjacency.SOURCE_NONE, r.waysFrom());
    }

    @Test
    void aPlatformDrawnAsAWay() {
        Way[] s = street();
        Way platform = way("public_transport", "platform", node(51.00005, 3.9993), node(51.00005, 3.9996));
        platform.put("highway", "platform");
        assertEquals(List.of(s[0]), StopAdjacency.of(platform).chosen());
    }

    /** Stored in the cache, shown in the report, and asked for again only for stops never looked at. */
    @Test
    void storedAndShown() throws Exception {
        OsmCacheDb.useDatabase(tempDir.resolve("osm_cache.duckdb"));
        OsmCacheDb.syncGtfsStops("feed", "SELECT * FROM (VALUES ('s1', 'One', 51.00006, 4.00002, 's1')) "
            + "t(stop_id, stop_name, lat, lon, stop_ref)", List.of("ref:De_Lijn"));
        Way[] s = street();
        Node p = platform(51.00006, 4.00002, "ref:De_Lijn", "s1", "name", "One");
        OsmCacheDb.ingest(ds.allPrimitives());
        assertEquals(java.util.Set.of("s1"), OsmCacheDb.unlinkedStopIds("feed", List.of("s1")));

        OsmCacheDb.storeStopAdjacency(StopAdjacency.of(List.of(p)));

        assertTrue(OsmCacheDb.unlinkedStopIds("feed", List.of("s1")).isEmpty(), "looked at once is enough");
        OsmCacheDb.Table t = OsmCacheDb.query("v_stop_adjacent");
        assertEquals(1, t.rows().size());
        Map<String, String> row = new java.util.HashMap<>();
        for (int i = 0; i < t.columns().size(); i++) {
            row.put(t.columns().get(i), t.rows().get(0).get(i));
        }
        assertEquals(s[1].getUniqueId() + ";" + s[0].getUniqueId(), row.get("way_ids"));
        assertEquals(String.valueOf(p.getUniqueId()), row.get("osm_id"));
        assertEquals(String.valueOf(s[1].getUniqueId()), row.get("arrive_way_id"));
        assertEquals(String.valueOf(s[0].getUniqueId()), row.get("depart_way_id"));
        assertEquals(StopAdjacency.SOURCE_DIRECTION, row.get("ways_from"));

        OsmCacheDb.removeRefs(List.of(new OsmCacheDb.ObjRef("n", p.getUniqueId())));
        assertTrue(OsmCacheDb.query("v_stop_adjacent").rows().isEmpty());
    }

    @Test
    void zeroLengthVectorTurnIsInfiniteNotNaN() {
        double angle = StopAdjacency.turn(new double[] {0.0, 0.0}, new double[] {10.0, 0.0});
        assertFalse(Double.isNaN(angle));
        assertEquals(Double.POSITIVE_INFINITY, angle);
        assertEquals(0.0, StopAdjacency.turn(new double[] {10.0, 0.0}, new double[] {5.0, 0.0}), 1e-6);
    }
}
