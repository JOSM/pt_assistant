// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.spi.preferences.Config;

/** Tests {@link GtfsShapeFinder} with a feed that has a line with two variants, each with a shape of its own. */
class GtfsShapeFinderTest {

    private static final List<LatLon> STOPS = List.of(new LatLon(50, 4), new LatLon(50.01, 4.01));

    @TempDir
    Path temp;
    private Path cache;

    @BeforeEach
    void feed() throws Exception {
        Preferences prefs = new Preferences();
        prefs.enableSaveOnPut(false);
        Config.setPreferencesInstance(prefs);
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
        cache = Files.createDirectories(temp.resolve("cache"));
        Path csv = Files.createDirectories(temp.resolve("feed"));
        write(csv, "agency", "agency_id,agency_name,agency_url,agency_timezone", "x,Buses,http://example.org,Europe/Brussels");
        write(csv, "routes", "route_id,agency_id,route_short_name,route_long_name,route_type", "r1,x,7,A - B,3", "r2,x,8,A - C,3");
        write(csv, "trips", "route_id,service_id,trip_id,shape_id", "r1,s,t1,7001", "r1,s,t2,7002", "r2,s,t3,8001");
        write(csv, "stops", "stop_id,stop_name,stop_lat,stop_lon", "a,A,50,4", "b,B,50.01,4.01", "c,C,50.02,4");
        write(csv, "stop_times", "trip_id,arrival_time,departure_time,stop_id,stop_sequence",
            "t1,08:00:00,08:00:00,a,1", "t1,08:10:00,08:10:00,b,2",
            "t2,09:00:00,09:00:00,b,1", "t2,09:10:00,09:10:00,a,2",
            "t3,09:00:00,09:00:00,a,1", "t3,09:10:00,09:10:00,c,2");
        write(csv, "calendar", "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date",
            "s,1,1,1,1,1,0,0,20260101,20261231");
        write(csv, "shapes", "shape_id,shape_pt_lat,shape_pt_lon,shape_pt_sequence",
            "7001,50,4,1", "7001,50.004,4,2", "7001,50.008,4.003,3", "7001,50.01,4.01,4",
            "7002,50.01,4.01,1", "7002,50.008,4.003,2", "7002,50.004,4,3", "7002,50,4,4",
            "8001,50,4,1", "8001,50.005,3.998,2", "8001,50.01,4.002,3", "8001,50.02,4,4");
        DuckDbGtfsFeed opened = DuckDbGtfsFeed.open(csv, cache);
        GtfsRecentFeeds.opened(cache, csv, opened.getDirectory(), List.of("Buses"));
    }

    private static void write(Path folder, String table, String... lines) throws Exception {
        Files.write(folder.resolve(table + ".txt"), List.of(lines));
    }

    @Test
    void theLineIsFoundInAFeedThatWasOpenedBefore() throws Exception {
        GtfsShapeFinder.Found found = GtfsShapeFinder.find("gw:buses:7002", STOPS, List.of(), cache);
        assertNotNull(found);
        assertEquals("7002", found.shapeId());
        assertEquals("7002", found.variants().get(0).getShapeId());
        assertEquals(2, found.shapes());
        assertEquals(List.of("r1"), List.copyOf(found.line().getRouteIds()));

        GtfsReferenceSnapshot line = found.capture(true, 12);
        assertEquals(List.of(12L, 0L), line.entries().stream().map(GtfsReferenceSnapshot.Entry::relationId).toList());
        assertEquals(List.of(4, 4), line.entries().stream().map(e -> e.shape().size()).toList());
        assertEquals(1, found.capture(false, 12).entries().size());
    }

    @Test
    void aShapeOfAnotherPlaceWithTheSameIdIsNotTaken() {
        assertNull(GtfsShapeFinder.find("7001", List.of(new LatLon(10, 10), new LatLon(10.1, 10)), List.of(), cache));
        assertNull(GtfsShapeFinder.find("9999", STOPS, List.of(), cache));
    }
}
