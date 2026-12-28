// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.ConnectException;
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
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.spi.preferences.Config;

class StopWayFetcherTest {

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
    void queryAsksForTheModesWaysAroundEachStop() {
        String q = StopWayFetcher.buildQuery(List.of(new LatLon(51.0, 4.0), new LatLon(51.1, 4.1)), "bus");
        assertTrue(q.contains("way(around:10,51.0000000,4.0000000)[highway];"), q);
        assertTrue(q.contains("way(around:10,51.1000000,4.1000000)[highway];"), q);
        assertTrue(q.contains("(._;>;);"), q);
        String tram = StopWayFetcher.buildQuery(List.of(new LatLon(51.0, 4.0)), "tram");
        assertTrue(tram.contains("[railway=tram]"), tram);
    }

    @Test
    void namedObjectsAreWhatAStopCanBeCalledAfter() {
        String q = StopWayFetcher.buildNamedQuery(List.of(new LatLon(51.0, 4.0)), 150);
        assertTrue(q.contains("way(around:150,51.0000000,4.0000000)[highway][name];"), q);
        assertTrue(q.contains("nwr(around:150,51.0000000,4.0000000)[name][~\"^(amenity|"), q);
        Way w = new Way();
        assertNull(StopWayFetcher.placeTag(w));
        w.put("building", "church");
        assertEquals("building=church", StopWayFetcher.placeTag(w));
        w.put("amenity", "place_of_worship");
        assertEquals("amenity=place_of_worship", StopWayFetcher.placeTag(w));
        Node station = new Node(new LatLon(51.0, 4.0));
        station.put("railway", "level_crossing");
        assertNull(StopWayFetcher.placeTag(station));
        station.put("railway", "station");
        assertEquals("railway=station", StopWayFetcher.placeTag(station));
    }

    @Test
    void aBusyServerIsAskedAgainAndABrokenOneIsNot() throws Exception {
        int[] asked = {0};
        OsmCacheUpdater.OverpassResult answer = new OsmCacheUpdater.OverpassResult(new DataSet(), null);
        assertSame(answer, StopWayFetcher.askPatiently("q", q -> {
            if (++asked[0] < 3) {
                throw new OsmCacheUpdater.HttpStatusException(429, "busy");
            }
            return answer;
        }, 1));
        assertEquals(3, asked[0]);
        asked[0] = 0;
        assertThrows(StopWayFetcher.BusyException.class, () -> StopWayFetcher.askPatiently("q", q -> {
            asked[0]++;
            throw new OsmCacheUpdater.HttpStatusException(429, "busy");
        }, 1));
        assertEquals(5, asked[0]);
        asked[0] = 0;
        assertThrows(OsmCacheUpdater.HttpStatusException.class, () -> StopWayFetcher.askPatiently("q", q -> {
            asked[0]++;
            throw new OsmCacheUpdater.HttpStatusException(400, "bad");
        }, 1));
        assertEquals(1, asked[0]);
        asked[0] = 0;
        assertThrows(ConnectException.class, () -> StopWayFetcher.askPatiently("q", q -> {
            asked[0]++;
            throw new ConnectException("refused");
        }, 1));
        assertEquals(3, asked[0]);
    }

    @Test
    void apiBoxIsAboutTheRequestedSize() {
        OsmCacheDb.BBox box = StopWayFetcher.box(new LatLon(51.0, 4.0), 40);
        LatLon sw = new LatLon(box.minLat(), box.minLon());
        LatLon se = new LatLon(box.minLat(), box.maxLon());
        LatLon nw = new LatLon(box.maxLat(), box.minLon());
        assertEquals(80, sw.greatCircleDistance(se), 1);
        assertEquals(80, sw.greatCircleDistance(nw), 1);
    }

    @Test
    void stopWaysAreReplacedPerStopAndRemovedWithTheStop() throws Exception {
        DataSet ds = new DataSet();
        Node stop = new Node(7, 1);
        stop.setCoor(new LatLon(51.0, 4.0));
        stop.put("highway", "bus_stop");
        ds.addPrimitive(stop);
        Node a = new Node(1, 1);
        a.setCoor(new LatLon(51.00005, 3.999));
        Node b = new Node(2, 1);
        b.setCoor(new LatLon(51.00005, 4.001));
        ds.addPrimitive(a);
        ds.addPrimitive(b);
        Way w = new Way(100, 3);
        w.setNodes(List.of(a, b));
        ds.addPrimitive(w);

        OsmCacheDb.ObjRef ref = new OsmCacheDb.ObjRef("n", 7);
        OsmCacheDb.storeStopWays(List.of(ref), List.of(OsmCacheDb.stopWayRow(stop, w, 0, 5.5, true)));
        OsmCacheDb.storeStopWays(List.of(ref), List.of(OsmCacheDb.stopWayRow(stop, w, 0, 5.6, true)));
        List<List<String>> rows = OsmCacheDb.select(
            "SELECT stop_type, stop_id, way_id, way_version, chosen, distance_m FROM osm_stop_way").rows();
        assertEquals(List.of(List.of("n", "7", "100", "3", "true", "5.6")), rows);

        OsmCacheDb.removeRefs(List.of(ref));
        assertEquals("0", OsmCacheDb.select("SELECT count(*) FROM osm_stop_way").rows().get(0).get(0));
    }
}
