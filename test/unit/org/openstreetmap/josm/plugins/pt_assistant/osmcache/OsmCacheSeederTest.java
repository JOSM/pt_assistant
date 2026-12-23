// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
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
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbBridge;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.BBox;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheUpdater.OverpassResult;
import org.openstreetmap.josm.spi.preferences.Config;

/** Tests the download of all public transport in the area of a feed, with a stand-in for Overpass. */
class OsmCacheSeederTest {
    private static final BBox ONE_TILE = new BBox(50.80, 4.60, 50.90, 4.80);
    private static final Set<String> BUS = Set.of("bus");

    @TempDir
    Path tempDir;

    private final List<String> queries = new ArrayList<>();
    private final List<Integer> waits = new ArrayList<>();
    private final Deque<OsmCacheUpdater.Job> jobs = new ArrayDeque<>();

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    @BeforeEach
    void useTestDb() {
        Assumptions.assumeTrue(DuckDbBridge.isAvailable(), "DuckDB JDBC not on test classpath");
        OsmCacheDb.useDatabase(tempDir.resolve("cache.duckdb"));
    }

    @AfterEach
    void resetDb() {
        OsmCacheDb.useDatabase(null);
    }

    private void run(OsmCacheSeeder.Source source) throws Exception {
        new OsmCacheSeeder("feed", ONE_TILE, BUS, query -> {
            queries.add(query);
            return source.get(query);
        }, (seconds, job) -> {
            waits.add(seconds);
            jobs.add(job);
        }).next();
        for (OsmCacheUpdater.Job job = jobs.poll(); job != null; job = jobs.poll()) {
            job.run();
        }
    }

    private static boolean isTile(String query) {
        return query.contains("->.stops");
    }

    private static Node stop(DataSet ds, long id, double lon) {
        Node n = new Node(id, 1);
        n.setCoor(new LatLon(50.85, lon));
        n.put("highway", "bus_stop");
        ds.addPrimitive(n);
        return n;
    }

    private static Relation route(DataSet ds, long id, String mode, Node... stops) {
        Relation r = new Relation(id, 1);
        r.put("type", "route");
        r.put("route", mode);
        for (Node n : stops) {
            r.addMember(new RelationMember("platform", n));
        }
        ds.addPrimitive(r);
        return r;
    }

    /** Returns two stops and a bus route for a tile; for the ways of routes, the bus route with its way. */
    private static OverpassResult answer(String query) {
        DataSet ds = new DataSet();
        Node a = stop(ds, 1, 4.65);
        Node b = stop(ds, 2, 4.70);
        Relation bus = route(ds, 11, "bus", a, b);
        Node from = new Node(21, 1);
        from.setCoor(new LatLon(50.8501, 4.65));
        Node to = new Node(22, 1);
        to.setCoor(new LatLon(50.8501, 4.70));
        ds.addPrimitive(from);
        ds.addPrimitive(to);
        Way w = new Way(31, 1);
        if (isTile(query)) {
            // not downloaded with the tile
            w = new Way(31);
            ds.addPrimitive(w);
        } else {
            w.put("highway", "residential");
            w.setNodes(List.of(from, to));
            ds.addPrimitive(w);
        }
        bus.addMember(new RelationMember("", w));
        return new OverpassResult(ds, null);
    }

    @Test
    void downloadsTheAreaThenTheWaysOfTheRoutesOfTheFeedsModes() throws Exception {
        assertNull(OsmCacheDb.latestAreaFetch(ONE_TILE, BUS));
        // of a mode that is not asked for: it is not in the answer, but that does not mean it is gone
        DataSet old = new DataSet();
        route(old, 12, "tram", stop(old, 1, 4.65), stop(old, 2, 4.70));
        route(old, 13, "bus", old.getNodes().toArray(new Node[0]));
        OsmCacheDb.ingestSnapshots(old.allPrimitives().stream().map(OsmCacheDb::snapshot).toList(),
            Instant.now().minus(Duration.ofDays(30)), false);
        run(OsmCacheSeederTest::answer);

        assertEquals(2, queries.size());
        assertTrue(queries.get(0).contains("\"^(bus)$\""), queries.get(0));
        assertTrue(isTile(queries.get(0)));
        assertTrue(queries.get(1).contains("rel(id:11)"), queries.get(1));
        assertEquals(Set.of(11L, 12L), Set.copyOf(OsmCacheDb.loadCachedRoutesInBbox(ONE_TILE).stream()
            .map(OsmCacheDb.CachedRouteRow::osmId).toList()));
        assertEquals(List.of(List.of("11")),
            OsmCacheDb.select("SELECT osm_id FROM osm_route WHERE shape IS NOT NULL").rows());
        assertNotNull(OsmCacheDb.latestCoveringStopBboxFetch(ONE_TILE));
        // the ways next to the stops are known from the route
        assertEquals(2, OsmCacheDb.linkedStops().size());
        // enough for the trips of a feed with buses, not for one with trams
        assertEquals(1, OsmCacheDb.latestCoveringRouteBboxFetch(ONE_TILE, BUS).routeCount());
        assertNull(OsmCacheDb.latestCoveringRouteBboxFetch(ONE_TILE, Set.of("bus", "tram")));
        assertNull(OsmCacheDb.latestCoveringRouteBboxFetch(ONE_TILE));
    }

    @Test
    void theAreaCountsAsDownloadedForItsModesAndSlightlyOtherStops() throws Exception {
        run(OsmCacheSeederTest::answer);
        assertNotNull(OsmCacheDb.latestAreaFetch(new BBox(50.79, 4.59, 50.91, 4.81), BUS));
        assertNull(OsmCacheDb.latestAreaFetch(new BBox(50.70, 4.59, 50.91, 4.81), BUS));
        assertNull(OsmCacheDb.latestAreaFetch(ONE_TILE, Set.of("bus", "tram")));
    }

    @Test
    void whatIsGoneFromOsmIsRemovedOnlyWhenAllArrived() throws Exception {
        DataSet old = new DataSet();
        stop(old, 99, 4.75);
        OsmCacheDb.ingestSnapshots(old.allPrimitives().stream().map(OsmCacheDb::snapshot).toList(),
            Instant.now().minus(Duration.ofDays(30)), false);
        run(query -> {
            if (isTile(query)) {
                return answer(query);
            }
            throw new IOException("offline");
        });
        assertEquals(3, OsmCacheDb.loadCachedStopsInBbox(ONE_TILE).size());
        assertNull(OsmCacheDb.latestAreaFetch(ONE_TILE, BUS));

        run(OsmCacheSeederTest::answer);
        assertEquals(2, OsmCacheDb.loadCachedStopsInBbox(ONE_TILE).size());
    }

    @Test
    void aBusyServerIsAskedTheSameAgainLater() throws Exception {
        run(query -> {
            if (queries.size() <= 3) {
                throw new OsmCacheUpdater.HttpStatusException(502, "busy");
            }
            return answer(query);
        });
        assertEquals(List.of(15, 30, 60), waits.subList(0, 3));
        assertEquals(1, Set.copyOf(queries.subList(0, 4)).size());
        assertNotNull(OsmCacheDb.latestAreaFetch(ONE_TILE, BUS));
    }

    @Test
    void aRequestThatIsTooMuchIsSplit() throws Exception {
        run(query -> queries.size() == 1
            ? new OverpassResult(new DataSet(), "runtime error: Query timed out") : answer(query));
        assertEquals(1 + 4 + 1, queries.size());
        assertEquals(5, Set.copyOf(queries.subList(0, 5)).size());
        assertNotNull(OsmCacheDb.latestAreaFetch(ONE_TILE, BUS));
    }

    @Test
    void aRequestThatKeepsTimingOutAtTheGatewayIsSplit() throws Exception {
        run(query -> {
            if (queries.size() <= OsmCacheSeeder.ATTEMPTS_BEFORE_SPLIT) {
                throw new OsmCacheUpdater.HttpStatusException(504, "timeout");
            }
            return answer(query);
        });
        assertEquals(OsmCacheSeeder.ATTEMPTS_BEFORE_SPLIT + 4 + 1, queries.size());
        assertNotNull(OsmCacheDb.latestAreaFetch(ONE_TILE, BUS));
    }

    @Test
    void stoppingEndsTheWaitForAnotherAttempt() throws Exception {
        OsmCacheSeeder seeder = new OsmCacheSeeder("feed", ONE_TILE, BUS, query -> {
            queries.add(query);
            throw new OsmCacheUpdater.HttpStatusException(502, "busy");
        }, (seconds, job) -> jobs.add(job));
        seeder.next();
        seeder.cancel();
        seeder.next();
        String message = OsmCacheStatus.get();
        // the attempt that was planned still comes, and does nothing
        OsmCacheStatus.set("something else");
        jobs.remove().run();
        assertEquals("something else", OsmCacheStatus.get());
        assertFalse(message.contains("Overpass did not deliver"), message);
        assertEquals(1, queries.size());
    }

    @Test
    void givesUpWhenNothingArrives() throws Exception {
        run(query -> {
            throw new IOException("offline");
        });
        assertEquals(OsmCacheSeeder.MAX_SPLITS + OsmCacheSeeder.MAX_ATTEMPTS, queries.size());
        assertNull(OsmCacheDb.latestAreaFetch(ONE_TILE, BUS));
    }

    @Test
    void stopsAfterTheCurrentRequest() throws Exception {
        OsmCacheSeeder[] seeder = new OsmCacheSeeder[1];
        seeder[0] = new OsmCacheSeeder("feed", ONE_TILE, BUS, query -> {
            queries.add(query);
            seeder[0].cancel();
            return answer(query);
        }, (seconds, job) -> jobs.add(job));
        seeder[0].next();
        jobs.remove().run();
        assertTrue(jobs.isEmpty());
        assertEquals(1, queries.size());
        // what arrived is kept, but the area is not complete
        assertEquals(2, OsmCacheDb.loadCachedStopsInBbox(ONE_TILE).size());
        assertNull(OsmCacheDb.latestCoveringStopBboxFetch(ONE_TILE));
    }

    @Test
    void tilesCoverTheAreaWithoutGaps() {
        List<BBox> tiles = OsmCacheSeeder.tiles(new BBox(50.0, 4.0, 50.6, 4.7), 0.2, 0.3);
        assertEquals(3 * 3, tiles.size());
        assertEquals(50.0, tiles.get(0).minLat());
        assertEquals(tiles.get(0).maxLon(), tiles.get(1).minLon());
        assertEquals(tiles.get(0).maxLat(), tiles.get(3).minLat());
        assertEquals(50.6, tiles.get(8).maxLat());
        assertEquals(4.7, tiles.get(8).maxLon());
    }

    @Test
    void theAreaReaches200MetresBeyondTheStops() {
        BBox area = OsmCacheSeeder.area(new BBox(50.8, 4.6, 50.9, 4.8));
        assertEquals(200, new LatLon(50.8, 4.6).greatCircleDistance(new LatLon(area.minLat(), 4.6)), 2);
        assertEquals(200, new LatLon(50.9, 4.8).greatCircleDistance(new LatLon(50.9, area.maxLon())), 2);
        assertFalse(area.maxLat() > 50.91);
    }
}
