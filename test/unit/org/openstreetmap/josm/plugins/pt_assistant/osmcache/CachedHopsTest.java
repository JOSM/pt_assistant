// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;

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

/** The routes of the cache with their ways from stop to stop. */
class CachedHopsTest {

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

    private static Relation route(DataSet ds, long id, String mode, List<Node> stops, List<Way> ways) {
        Relation r = new Relation(id, 3);
        r.put("type", "route");
        r.put("route", mode);
        r.put("ref", "12");
        stops.forEach(s -> r.addMember(new RelationMember("stop", s)));
        ways.forEach(w -> r.addMember(new RelationMember("", w)));
        ds.addPrimitive(r);
        return r;
    }

    @Test
    void theHopsOfACachedRouteAreThoseOfTheLoadedOne() throws Exception {
        DataSet ds = new DataSet();
        List<Node> stops = new java.util.ArrayList<>();
        List<Way> ways = new java.util.ArrayList<>();
        Node from = node(ds, 1, 0);
        for (int i = 0; i < 5; i++) {
            Node to = node(ds, 10 + i, 0.002 * i + 0.002);
            if (i % 2 == 0) {
                Node stop = node(ds, 20 + i, 0.002 * i + 0.001, "public_transport", "stop_position", "bus", "yes", "name", "S" + i);
                stops.add(stop);
                ways.add(way(ds, 100 + i, from, stop, to));
            } else {
                ways.add(way(ds, 100 + i, to, from)); // drawn against the way of the route
            }
            from = to;
        }
        Relation bus = route(ds, 50, "bus", stops, ways);
        route(ds, 51, "tram", stops, ways);
        route(ds, 52, "bus", stops.subList(0, 2), ways.subList(0, 3));
        OsmCacheDb.ingest(ds.allPrimitives());

        List<CachedHops.Route> found = CachedHops.read("bus", stops.stream().map(LearnedHops::key).toList());
        assertEquals(List.of(50L), found.stream().map(CachedHops.Route::relationId).toList());
        assertEquals("12", found.get(0).ref());
        assertEquals(LearnedHops.hopsOf(bus, Double.NaN).stream().map(LearnedHops.Hop::wayIds).toList(),
            found.get(0).hops().stream().map(LearnedHops.Hop::wayIds).toList());
        assertEquals(LearnedHops.hopsOf(bus, Double.NaN).stream().map(LearnedHops.Hop::toPosition).toList(),
            found.get(0).hops().stream().map(LearnedHops.Hop::toPosition).toList());
        assertEquals(List.of(), CachedHops.read("bus", List.of("n999")));
    }
}
