// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariantSchedule;
import org.openstreetmap.josm.spi.preferences.Config;

/** Tests {@link GtfsTerminusBays} and what is made of the variants it takes together. */
class GtfsTerminusBaysTest {

    private static final Map<String, GtfsStop> STOPS = Map.of(
        "a", new GtfsStop("a", "", "Start", 48.10, 17.0),
        "b", new GtfsStop("b", "", "Middle", 48.20, 17.0),
        "c1", new GtfsStop("c1", "", "Station", 48.3000, 17.0),
        "c2", new GtfsStop("c2", "", "Station", 48.3005, 17.0),
        "far", new GtfsStop("far", "", "Station", 48.3100, 17.0),
        "other", new GtfsStop("other", "", "Church", 48.3001, 17.0),
        "p1", new GtfsStop("p1", "", "Station perron 1", 48.3000, 17.0),
        "p2", new GtfsStop("p2", "", "Station perron 2", 48.3001, 17.0));

    @TempDir
    Path tempDir;

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    private static boolean same(List<String> a, List<String> b) {
        return GtfsTerminusBays.differOnlyInBay(a, b, STOPS);
    }

    @Test
    void onlyAnotherBayOfTheSameStationIsTheSameRoute() {
        assertTrue(same(List.of("a", "b", "c1"), List.of("a", "b", "c2")), "at the end");
        assertTrue(same(List.of("c1", "b", "a"), List.of("c2", "b", "a")), "at the start");
        assertTrue(same(List.of("a", "b", "p1"), List.of("a", "b", "p2")), "the bay is in the name");
        assertFalse(same(List.of("a", "b", "c1"), List.of("a", "b", "other")), "another stop close by");
        assertFalse(same(List.of("a", "b", "c1"), List.of("a", "b", "far")), "the same name 1 km away");
        assertFalse(same(List.of("a", "c1", "b"), List.of("a", "c2", "b")), "not at the terminus");
        assertFalse(same(List.of("a", "b", "c1"), List.of("a", "c1")), "a shorter one");
    }

    @Test
    void theStationOfTheFeedDecidesWhereThereIsOne() {
        Map<String, GtfsStop> stops = Map.of(
            "a", STOPS.get("a"),
            "x", new GtfsStop("x", "", "Bay X", 48.3, 17.0, "", "st1"),
            "y", new GtfsStop("y", "", "Upper level", 48.304, 17.0, "", "st1"),
            "z", new GtfsStop("z", "", "Bay X", 48.3, 17.0, "", "st2"));
        assertTrue(GtfsTerminusBays.differOnlyInBay(List.of("a", "x"), List.of("a", "y"), stops));
        assertFalse(GtfsTerminusBays.differOnlyInBay(List.of("a", "x"), List.of("a", "z"), stops));
    }

    @Test
    void theRouteKeepsItsBay() {
        DataSet ds = new DataSet();
        Relation route = new Relation(10, 1);
        for (String id : List.of("a", "b", "c2")) {
            GtfsStop s = STOPS.get(id);
            Node n = new Node(ds.allPrimitives().size() + 1L, 1);
            n.setCoor(new LatLon(s.getLat(), s.getLon()));
            n.put("public_transport", "platform");
            ds.addPrimitive(n);
            route.addMember(new RelationMember("platform", n));
        }
        ds.addPrimitive(route);
        GtfsVariant busy = new GtfsVariant("r", List.of("a", "b", "c1"), 8, "sh1", "");
        GtfsVariant rare = new GtfsVariant("r", List.of("a", "b", "c2"), 1, "sh2", "");
        GtfsVariant folded = GtfsTerminusBays.fold(List.of(busy, rare), STOPS).get(0);
        assertEquals(busy.getStopIds(), folded.getStopIds(), "a new route gets the busiest bay");
        var index = GtfsOsmIntegrator.indexPlatformsByRef(ds, GtfsOperatorProfile.GENERIC);
        GtfsVariant kept = GtfsOsmIntegrator.atBayOfRoute(folded, List.of(route), STOPS, index, ds, GtfsOperatorProfile.GENERIC);
        assertEquals(rare.getStopIds(), kept.getStopIds());
        assertEquals("sh2", kept.getShapeId());
        assertEquals(9, kept.getTripCount());
        assertSame(folded, GtfsOsmIntegrator.atBayOfRoute(folded, List.of(), STOPS, index, ds, GtfsOperatorProfile.GENERIC));
    }

    @Test
    void tripsHoursAndShorterVariantsOfAllBaysGoTogether() throws Exception {
        write("trips", "SELECT * FROM (VALUES ('t1', 'r', 'svc', 'sh1'), ('t2', 'r', 'svc', 'sh1'), "
            + "('t3', 'r', 'svc', 'sh2'), ('t4', 'r', 'svc', 'sh3')) t(trip_id, route_id, service_id, shape_id)");
        write("stop_times", "SELECT * FROM (VALUES "
            + "('t1', 'a', 1, '08:00:00'), ('t1', 'b', 2, '08:10:00'), ('t1', 'c1', 3, '08:20:00'), "
            + "('t2', 'a', 1, '09:00:00'), ('t2', 'b', 2, '09:10:00'), ('t2', 'c1', 3, '09:20:00'), "
            + "('t3', 'a', 1, '15:00:00'), ('t3', 'b', 2, '15:10:00'), ('t3', 'c2', 3, '15:20:00'), "
            // shorter, and to the bay used least
            + "('t4', 'b', 1, '16:00:00'), ('t4', 'c2', 2, '16:10:00')) t(trip_id, stop_id, stop_sequence, departure_time)");
        write("stops", "SELECT * FROM (VALUES ('a', 'Start', 48.1, 17.0), ('b', 'Middle', 48.2, 17.0), "
            + "('c1', 'Station', 48.3, 17.0), ('c2', 'Station', 48.3005, 17.0)) t(stop_id, stop_name, stop_lat, stop_lon)");
        write("calendar", "SELECT 'svc' AS service_id, 1 AS monday, 1 AS tuesday, 1 AS wednesday, 1 AS thursday, "
            + "1 AS friday, 0 AS saturday, 0 AS sunday, '20261207' AS start_date, '20261211' AS end_date");
        DuckDbGtfsFeed feed = new DuckDbGtfsFeed(tempDir);

        List<GtfsVariant> variants = feed.loadRouteVariants(List.of("r"), true);
        assertEquals(1, variants.size());
        GtfsVariant v = variants.get(0);
        assertEquals(List.of("a", "b", "c1"), v.getStopIds());
        assertEquals(3, v.getTripCount());
        assertEquals(List.of("t1", "t2", "t3"), v.getTripIds());
        assertEquals(Set.of("a", "b", "c1", "c2"), v.getAllStopIds());
        assertEquals(List.of("sh3"), v.getSubVariants().stream().map(GtfsVariant::getShapeId).toList());
        assertEquals(2, feed.loadRouteVariants(List.of("r"), false).size());

        List<GtfsVariantSchedule> schedules = feed.loadSchedules(List.of("r"), variants);
        assertEquals(1, schedules.size());
        assertEquals(3, schedules.get(0).getTripCount());
        assertTrue(schedules.get(0).getGridAvg()[0][15] > 0, "the trip of the other bay counts");

        // what is stored for the trip changes check: each bay, with the hours of all of them
        var stored = GtfsTripVariantCache.readFromFeed(feed, List.of("r"));
        assertEquals(3, stored.size());
        List<String> hours = stored.stream().filter(r -> r.stopIds().size() == 3).map(r -> r.openingHours()).toList();
        assertEquals(2, hours.size());
        assertEquals(hours.get(0), hours.get(1));
        assertEquals(schedules.get(0).getOpeningHours(), hours.get(0));
    }

    private void write(String table, String query) throws Exception {
        try (Connection conn = DuckDbBridge.openConnection(); Statement st = conn.createStatement()) {
            st.execute("COPY (" + query + ") TO '"
                + DuckDbBridge.escapeSqlString(tempDir.resolve(table + ".parquet").toString()) + "' (FORMAT PARQUET)");
        }
    }
}
