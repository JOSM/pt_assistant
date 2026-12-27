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

    /**
     * A road h1-h2 to a loop at its east end, and stops on both sides of it: halfway h1 and where h1 and h2 meet.
     *
     * @param split whether the loop is mapped as two ways
     * @param atLoop whether there is a stop at the loop
     */
    private final class Spoon {
        private final Way h1;
        private final Way h2;
        private final Node outMiddle;
        private final Node outJoint;
        private final Node backJoint;
        private final Node backMiddle;
        private final Relation route = new Relation(nextId++, 1);

        Spoon(boolean split, boolean atLoop) {
            ds = new DataSet();
            Node a = node(51.0, 3.996);
            Node j = node(51.0, 4.0);
            Node c = node(51.0, 4.004);
            Node south = node(50.9995, 4.005);
            Node far = node(51.0, 4.006);
            Node north = node(51.0005, 4.005);
            h1 = way("highway", "residential", a, j);
            h2 = way("highway", "residential", j, c);
            List<Way> loop = split ? List.of(way("highway", "residential", c, south, far),
                way("highway", "residential", far, north, c)) : List.of(way("highway", "residential", c, south, far, north, c));
            outMiddle = platform(50.99994, 3.998);
            outJoint = platform(50.99994, 4.00002);
            backJoint = platform(51.00006, 4.00002);
            backMiddle = platform(51.00006, 3.998);
            route.put("type", "route");
            route.put("route", "bus");
            stops(outMiddle, outJoint);
            if (atLoop) {
                stops(platform(51.0, 4.00608));
            }
            stops(backJoint, backMiddle);
            ways(h1, h2);
            loop.forEach(this::ways);
            ways(h2, h1);
            ds.addPrimitive(route);
        }

        private void stops(Node... stops) {
            for (Node n : stops) {
                route.addMember(new RelationMember("platform", n));
            }
        }

        private void ways(Way... ways) {
            for (Way w : ways) {
                route.addMember(new RelationMember("", w));
            }
        }
    }

    private static void assertTurn(Way arrive, boolean arriveForward, Way depart, boolean departForward, Node stop) {
        StopAdjacency.Result r = StopAdjacency.of(stop);
        assertSame(arrive, r.arrive());
        assertEquals(arriveForward, r.arriveForward());
        assertSame(depart, r.depart());
        assertEquals(departForward, r.departForward());
        assertFalse(r.bothDirections());
    }

    @Test
    void onTheRoadToALoopEachSideHasItsOwnDirection() {
        for (int i = 0; i < 4; i++) {
            Spoon s = new Spoon(i % 2 == 1, i > 1);
            assertTurn(s.h1, true, s.h1, true, s.outMiddle);
            assertTurn(s.h1, true, s.h2, true, s.outJoint);
            assertTurn(s.h2, false, s.h1, false, s.backJoint);
            assertTurn(s.h1, false, s.h1, false, s.backMiddle);
            assertEquals(StopAdjacency.SOURCE_ROUTES, StopAdjacency.of(s.backJoint).waysFrom());
        }
    }

    /** With a stop at the loop the order is certain, also for a platform that is on the other side of the road. */
    @Test
    void theOrderOfTheStopsComesBeforeTheSideOfTheRoad() {
        Spoon s = new Spoon(false, true);
        s.outJoint.setCoor(new LatLon(51.00006, 3.99998));
        assertTurn(s.h1, true, s.h2, true, s.outJoint);
    }

    @Test
    void aStopThatIsServedOnTheWayOutAndBackHasBothDirections() {
        Spoon s = new Spoon(false, true);
        s.route.setMembers(s.route.getMembers().stream()
            .map(m -> m.getMember() == s.backJoint ? new RelationMember("platform", s.outJoint) : m).toList());
        StopAdjacency.Result r = StopAdjacency.of(s.outJoint);
        assertTrue(r.bothDirections());
        assertEquals(java.util.Set.of(s.h1, s.h2), java.util.Set.copyOf(r.chosen()));
    }

    @Test
    void theDirectionWithoutRoutesComesFromTheSideOrTheOneway() {
        Way[] s = street();
        assertTurn(s[0], false, s[0], false, platform(51.00006, 3.9995));
        assertTurn(s[0], true, s[0], true, platform(50.99994, 3.9995));
        assertNull(StopAdjacency.of(platform(51.0, 3.9995)).arriveForward(), "on the line of the road");
        s[0].put("oneway", "yes");
        assertTurn(s[0], true, s[0], true, platform(51.00006, 3.9995));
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

    private static String stored(String columns, Node stop) throws Exception {
        return String.join(" ", OsmCacheDb.select("SELECT " + columns + " FROM osm_stop_link WHERE stop_id = "
            + stop.getUniqueId()).rows().stream().map(r -> String.join("/", r)).toList());
    }

    /** A way that was split at a stop is uploaded: the cache had it as the only way there. */
    @Test
    void anUploadedSplitGivesTheStopTheWayItArrivesOnAndTheOneItDepartsOn() throws Exception {
        OsmCacheDb.useDatabase(tempDir.resolve("osm_cache.duckdb"));
        ds = new DataSet();
        Node a = node(51.0, 3.999);
        Node j = node(51.0, 4.0);
        Node b = node(51.0, 4.001);
        Way road = way("highway", "residential", a, j, b);
        Node p = platform(51.00006, 4.00002);
        Node unknown = platform(50.99994, 4.00002);
        OsmCacheDb.ingest(ds.allPrimitives());
        OsmCacheDb.storeStopAdjacency(StopAdjacency.of(List.of(p)));
        String single = road.getUniqueId() + "/" + road.getUniqueId();
        assertEquals(single, stored("arrive_way_id, depart_way_id", p));

        road.setNodes(List.of(a, j));
        road.setModified(true);
        Way piece = new Way();
        piece.setNodes(List.of(j, b));
        piece.put("highway", "residential");
        ds.addPrimitive(piece);
        UploadWatch.note(List.of(piece), List.of(road), List.of());
        assertFalse(UploadWatch.dataSetChanged(ds), "not uploaded yet");
        assertEquals(single, stored("arrive_way_id, depart_way_id", p));

        piece.setOsmId(9000, 1);
        piece.setModified(false);
        road.setOsmId(road.getId(), 2);
        road.setModified(false);
        assertTrue(UploadWatch.dataSetChanged(ds), "only ways were uploaded");
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        OsmCacheUpdater.submitUpload(done::countDown);
        assertTrue(done.await(30, java.util.concurrent.TimeUnit.SECONDS));

        assertEquals("9000/" + road.getUniqueId(), stored("arrive_way_id, depart_way_id", p));
        assertEquals("", stored("arrive_way_id", unknown),
            "never looked at, and the layer may lack roads there: still to be asked for");
    }

    /** The cache knows a road near the stop that is not in the layer: what the layer has is not the whole picture. */
    @Test
    void aStopWithARoadThatIsNotLoadedKeepsWhatTheCacheHas() throws Exception {
        OsmCacheDb.useDatabase(tempDir.resolve("osm_cache.duckdb"));
        Way[] s = street();
        Node p = platform(51.00006, 4.00002);
        OsmCacheDb.storeStopAdjacency(StopAdjacency.of(List.of(p)));
        List<StopAdjacency.Result> fresh = StopAdjacency.of(List.of(p));
        String before = stored("checked_at", p);

        OsmCacheDb.updateStopAdjacency(fresh, java.util.Set.of(), java.util.Set.of(s[0].getUniqueId()));
        assertEquals(before, stored("checked_at", p));

        OsmCacheDb.updateStopAdjacency(fresh, java.util.Set.of(p), java.util.Set.of(s[0].getUniqueId()));
        assertFalse(before.equals(stored("checked_at", p)), "the area around it was downloaded");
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
        // north of a west-east street, so going west
        assertEquals("false", row.get("arrive_forward"));
        assertEquals("false", row.get("depart_forward"));
        assertEquals("false", row.get("both_directions"));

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
