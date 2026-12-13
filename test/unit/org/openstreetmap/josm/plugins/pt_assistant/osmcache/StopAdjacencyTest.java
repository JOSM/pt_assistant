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
        assertEquals(List.of(s[1], s[0]), r.chosen(), "the nearest first, then the one it continues into");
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

        OsmCacheDb.removeRefs(List.of(new OsmCacheDb.ObjRef("n", p.getUniqueId())));
        assertTrue(OsmCacheDb.query("v_stop_adjacent").rows().isEmpty());
    }
}
