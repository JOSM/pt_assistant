// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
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
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison;
import org.openstreetmap.josm.spi.preferences.Config;

class RouteShapeTest {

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

    @Test
    void encodingRoundTrips() {
        List<LatLon> line = List.of(new LatLon(51.02503, 4.47712), new LatLon(51.0, 4.0), new LatLon(-33.9, 151.2));
        List<LatLon> back = ShapeCodec.decode(ShapeCodec.encode(line));
        assertEquals(3, back.size());
        for (int i = 0; i < 3; i++) {
            assertTrue(line.get(i).greatCircleDistance(back.get(i)) < 1.5, back.get(i).toString());
        }
    }

    @Test
    void simplifyKeepsCornersAndDropsStraightPoints() {
        List<LatLon> line = new ArrayList<>();
        for (int i = 0; i <= 10; i++) {
            line.add(new LatLon(51.0, 4.0 + i * 0.001)); // straight east
        }
        for (int i = 1; i <= 10; i++) {
            line.add(new LatLon(51.0 + i * 0.001, 4.01)); // then straight north
        }
        List<LatLon> s = ShapeCodec.simplify(line, ShapeCodec.TOLERANCE_M);
        assertEquals(List.of(line.get(0), line.get(10), line.get(20)), s);
    }

    /** Two ways east then north, the second drawn backwards; a platform way that must not count. */
    private static Relation route(DataSet ds) {
        Node a = node(ds, 1, 51.0, 4.0);
        Node b = node(ds, 2, 51.0, 4.01);
        Node c = node(ds, 3, 51.01, 4.01);
        Way w1 = way(ds, 100, a, b);
        Way w2 = way(ds, 101, c, b);
        Relation r = new Relation(10, 3);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("ref", "538");
        r.addMember(new RelationMember("", w1));
        r.addMember(new RelationMember("", w2));
        ds.addPrimitive(r);
        return r;
    }

    private static Node node(DataSet ds, long id, double lat, double lon) {
        Node n = new Node(id, 1);
        n.setCoor(new LatLon(lat, lon));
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

    @Test
    void shapeIsStoredAndKept() throws Exception {
        DataSet full = new DataSet();
        route(full);
        OsmCacheDb.ingest(full.allPrimitives());
        GpxRouteComparison.OsmShape shape = OsmCacheDb.routeShape(10);
        assertNotNull(shape);
        assertEquals(3, shape.points().size());
        assertFalse(shape.hasGaps());
        // the second way was turned around: the line runs a -> b -> c
        assertTrue(shape.points().get(2).greatCircleDistance(new LatLon(51.01, 4.01)) < 2);

        // the same relation version without its ways (e.g. from a stop-only download) keeps the shape
        DataSet bare = new DataSet();
        Relation r = new Relation(10, 3);
        r.put("type", "route");
        r.put("route", "bus");
        Way w1 = new Way(100);
        Way w2 = new Way(101);
        bare.addPrimitive(w1);
        bare.addPrimitive(w2);
        r.addMember(new RelationMember("", w1));
        r.addMember(new RelationMember("", w2));
        bare.addPrimitive(r);
        OsmCacheDb.ingest(bare.allPrimitives());
        assertNotNull(OsmCacheDb.routeShape(10));
        assertNull(GpxRouteComparison.osmShape(r), "incomplete ways give no shape");

        // the comparison falls back to the stored shape for that relation
        List<LatLon> gpx = List.of(new LatLon(51.0, 4.0), new LatLon(51.0, 4.01), new LatLon(51.01, 4.01));
        List<GpxRouteComparison.ComparisonResult> results = GpxRouteComparison.compare(
            ComposedBusRoutes.build(List.of(r)), List.of(new GpxRouteComparison.TrackEntry("538", gpx)),
            25, 50, 500, rel -> {
                try {
                    return OsmCacheDb.routeShape(rel.getUniqueId());
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
        assertEquals(1, results.size());
        assertTrue(results.get(0).fromCachedShape());
        assertTrue(results.get(0).maxDeviationMetres() < 5, String.valueOf(results.get(0).maxDeviationMetres()));
        assertEquals(results.get(0).gpxLengthMetres(), results.get(0).osmLengthMetres(), 5);
    }
}
