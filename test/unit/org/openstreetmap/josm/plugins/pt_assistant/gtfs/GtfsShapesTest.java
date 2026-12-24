// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.spi.preferences.Config;

/** Tests which shapes of a feed are used, with and without a shape_id for the trips. */
class GtfsShapesTest {

    /** Stops a, b and c, 1.1 km apart to the north; the road makes a detour of 200 m to the east between them. */
    private static final double[][] STOPS = {{48.10, 17.0}, {48.11, 17.0}, {48.12, 17.0}};
    private static final double DETOUR = 0.0027;

    @TempDir
    Path dir;

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
    }

    /** The road, with a point every 110 m, {@code east} of the stops between them. */
    private static List<double[]> road(double east) {
        List<double[]> points = new ArrayList<>();
        for (int i = 0; i <= 20; i++) {
            points.add(new double[] {48.10 + i * 0.001, i % 10 == 0 ? 17.0 : 17.0 + east});
        }
        return points;
    }

    private static List<double[]> reversed(List<double[]> points) {
        List<double[]> result = new ArrayList<>(points);
        java.util.Collections.reverse(result);
        return result;
    }

    private DuckDbGtfsFeed feed(String shapeOfTrip, Map<String, List<double[]>> shapes) throws Exception {
        write("routes", "route_id,route_short_name,route_type", List.of("r,1,3"));
        write("trips", shapeOfTrip == null ? "route_id,service_id,trip_id" : "route_id,service_id,trip_id,shape_id",
            List.of("r,s,t" + (shapeOfTrip == null ? "" : "," + shapeOfTrip)));
        write("stops", "stop_id,stop_name,stop_lat,stop_lon", List.of("a,A,48.10,17.0", "b,B,48.11,17.0", "c,C,48.12,17.0"));
        write("stop_times", "trip_id,arrival_time,departure_time,stop_id,stop_sequence",
            List.of("t,8:00:00,8:00:00,a,1", "t,8:05:00,8:05:00,b,2", "t,8:10:00,8:10:00,c,3"));
        List<String> rows = new ArrayList<>();
        shapes.forEach((id, points) -> {
            for (int i = 0; i < points.size(); i++) {
                rows.add(id + "," + points.get(i)[0] + "," + points.get(i)[1] + "," + (i + 1));
            }
        });
        write("shapes", "shape_id,shape_pt_lat,shape_pt_lon,shape_pt_sequence", rows);
        return new DuckDbGtfsFeed(dir);
    }

    private void write(String table, String header, List<String> rows) throws Exception {
        Files.writeString(dir.resolve(table + ".txt"), header + "\n" + String.join("\n", rows) + "\n");
    }

    private static List<String> found(DuckDbGtfsFeed feed) throws Exception {
        GtfsVariant variant = feed.loadStopPatterns(List.of("r"), false, 1).get(0);
        return feed.findShapes(List.of(variant), feed.loadStops(variant.getStopIds())).get(variant).stream()
            .map(GtfsShapes.Candidate::shapeId).toList();
    }

    @Test
    void straightLinesBetweenTheStopsAreNotLoadedThoughTheFeedLinksThem() throws Exception {
        DuckDbGtfsFeed feed = feed("lines", Map.of("lines", List.of(STOPS), "dense", road(0), "road", road(DETOUR)));
        assertTrue(feed.linksShapes());
        assertEquals("lines", feed.loadStopPatterns(List.of("r"), false, 1).get(0).getShapeId(), "still its reference");
        assertEquals(Set.of("road"), feed.loadShapes(List.of("lines", "dense", "road", "unknown")).keySet());
        assertEquals(Set.of("lines", "dense"), feed.shapesThatOnlyConnectStops(List.of("lines", "dense", "road", "unknown")));
    }

    @Test
    void theShapeAlongTheRoadIsFoundWhereTheFeedDoesNotLinkIt() throws Exception {
        List<double[]> skipsTheMiddle = new ArrayList<>(road(DETOUR));
        skipsTheMiddle.set(10, new double[] {48.11, 17.0 + DETOUR});
        DuckDbGtfsFeed feed = feed(null, Map.of("lines", List.of(STOPS), "road", road(DETOUR),
            "back", reversed(road(DETOUR)), "misses", skipsTheMiddle, "part", road(DETOUR).subList(0, 11)));
        assertFalse(feed.linksShapes());
        assertEquals(List.of("road"), found(feed));
    }

    @Test
    void anEmptyColumnDoesNotLinkShapesEither() throws Exception {
        assertFalse(feed("", Map.of("road", road(DETOUR))).linksShapes());
    }

    @Test
    void shapesMostlyOfLongStraightPiecesAreNotOffered() throws Exception {
        assertEquals(List.of(), found(feed(null, Map.of("rough",
            List.of(STOPS[0], new double[] {48.105, 17.001}, STOPS[1], STOPS[2])))));
    }

    @Test
    void onlyDifferentRoadsAreAChoice() throws Exception {
        assertEquals(List.of("road", "west"), found(feed(null, Map.of("road", road(DETOUR),
            "same", road(DETOUR + 0.0001), "west", road(-DETOUR)))));
    }
}
