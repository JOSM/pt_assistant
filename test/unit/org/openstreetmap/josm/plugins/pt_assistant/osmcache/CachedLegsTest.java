// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import org.openstreetmap.josm.spi.preferences.Config;

class CachedLegsTest {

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

    /** The cache gives the legs of the route as it was stored: a leg per pair of stops, its ways in travel order. */
    @Test
    void theLegsComeBackAsStoredInTheDirectionOfTravel() throws Exception {
        DataSet ds = new DataSet();
        Node a = node(ds, 1, 0, "public_transport", "stop_position", "bus", "yes", "name", "Start");
        Node b = node(ds, 2, 0.001);
        Node c = node(ds, 3, 0.002);
        Node m = node(ds, 4, 0.0025, "public_transport", "stop_position", "bus", "yes", "name", "Middle");
        Node d = node(ds, 5, 0.003);
        Way ab = way(ds, 100, a, b);
        Way cb = way(ds, 101, c, b); // drawn against the way of the route
        Way cd = way(ds, 102, c, m, d);
        Relation r = new Relation(10, 3);
        r.put("type", "route");
        r.put("route", "bus");
        r.addMember(new RelationMember("stop", a));
        r.addMember(new RelationMember("stop", m));
        r.addMember(new RelationMember("", ab));
        r.addMember(new RelationMember("", cb));
        r.addMember(new RelationMember("", cd));
        ds.addPrimitive(r);
        OsmCacheDb.ingest(ds.allPrimitives());

        List<CachedLegs.Leg> legs = CachedLegs.read(10);
        assertEquals(1, legs.size());
        assertEquals(3, legs.get(0).ways().size());
        List<LatLon> second = legs.get(0).ways().get(1).points();
        assertTrue(second.get(0).lon() < second.get(second.size() - 1).lon(),
            "the second way is driven from b to c, against its drawing direction");
        assertTrue(CachedLegs.read(999).isEmpty(), "a route the cache does not have");
    }

    private static final LatLon A = new LatLon(51.0, 4.0);
    /** About 5 m beside the straight line, too little for the simplified shape. */
    private static final LatLon BEND = new LatLon(51.00005, 4.001);
    private static final LatLon B = new LatLon(51.0, 4.002);

    private static DataSet data(LatLon... points) {
        DataSet ds = new DataSet();
        Way way = new Way(7, 1);
        for (LatLon p : points) {
            Node node = new Node(p);
            ds.addPrimitive(node);
            way.addNode(node);
        }
        ds.addPrimitive(way);
        return ds;
    }

    @Test
    void theLineFollowsTheBendsOfTheWayInTheData() {
        List<LatLon> stored = ShapeCodec.simplify(List.of(A, BEND, B), ShapeCodec.TOLERANCE_M);
        assertEquals(List.of(A, B), stored, "the bend is not in the cache");
        assertEquals(List.of(A, BEND, B), new CachedLegs.CachedWay(7, true, stored).line(data(A, BEND, B)));
        assertEquals(List.of(B, BEND, A), new CachedLegs.CachedWay(7, false, List.of(B, A)).line(data(A, BEND, B)));
    }

    @Test
    void theStoredShapeIsUsedWhenTheDataHasNotTheSameWay() {
        CachedLegs.CachedWay way = new CachedLegs.CachedWay(7, true, List.of(A, B));
        assertEquals(List.of(A, B), way.line(new DataSet()), "not loaded");
        assertEquals(List.of(A, B), way.line(data(A, BEND)), "split");
    }
}
