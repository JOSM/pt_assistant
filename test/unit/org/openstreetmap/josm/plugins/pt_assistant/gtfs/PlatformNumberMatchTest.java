// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;

/** The feed of Żyrardów, where the stop_code is 01 or 02 at every stop: that of the platforms on both sides of a street. */
class PlatformNumberMatchTest {
    private static final GtfsOperatorProfile GENERIC = GtfsOperatorProfile.GENERIC;
    private final DataSet ds = new DataSet();

    private Node platform(double lat, double lon, String... tags) {
        Node n = new Node(new LatLon(lat, lon));
        n.put("public_transport", "platform");
        for (int i = 0; i < tags.length; i += 2) {
            n.put(tags[i], tags[i + 1]);
        }
        ds.addPrimitive(n);
        return n;
    }

    private OsmPrimitive match(GtfsStop stop, GtfsStop... others) {
        Map<String, GtfsStop> stops = new java.util.HashMap<>(Map.of(stop.getStopId(), stop));
        for (GtfsStop other : others) {
            stops.put(other.getStopId(), other);
        }
        return GtfsOsmIntegrator.findMatchingPlatform(stop, GtfsOsmIntegrator.indexPlatformsByRef(ds, GENERIC), ds, GENERIC,
            stops);
    }

    private static GtfsStop stop(String id, String code, String name, double lat, double lon) {
        return new GtfsStop(id, code, name, lat, lon, "");
    }

    @Test
    void thePlatformNumberOfAStopFurtherOnIsNoMatch() {
        platform(52.0617, 20.4483, "local_ref", "01");
        GtfsStop stop = stop("spokojna-01", "01", "Spokojna", 52.06344, 20.44634);
        assertNull(match(stop));
        Node own = platform(52.06345, 20.44640);
        assertSame(own, match(stop));
    }

    @Test
    void aPlatformNumberInTheSameStationCounts() {
        platform(52.0600, 20.4400, "local_ref", "3");
        Node own = platform(52.0600, 20.4403, "local_ref", "4");
        assertSame(own, match(stop("bay-4", "4", "Station", 52.0600, 20.44017)));
    }

    /** In Żyrardów the platform with local_ref=02 is at the stop that ends in 01, and the other way round. */
    @Test
    void platformsNumberedTheOtherWayRoundGoByPlace() {
        Node two = platform(52.059026, 20.451326, "local_ref", "02");
        Node one = platform(52.059010, 20.451096, "local_ref", "01");
        platform(52.0592, 20.4513);
        GtfsStop first = stop("mireckiego-01", "01", "Mireckiego", 52.0590439, 20.4513305);
        GtfsStop second = stop("mireckiego-02", "02", "Mireckiego", 52.0590603, 20.451101);
        assertSame(two, match(first, second));
        assertSame(one, match(second, first));
    }

    @Test
    void aUniqueReferenceIsStillFoundFurtherOff() {
        Node own = platform(52.0617, 20.4483, "ref", "509871", "local_ref", "509871");
        assertSame(own, match(stop("s", "509871", "Spokojna", 52.0634, 20.4463)));
        Node byId = platform(52.0650, 20.4463, "gtfs:stop_id", "x-01");
        assertSame(byId, match(stop("x-01", "01", "X", 52.0634, 20.4463)));
    }

    @Test
    void thePlatformOfTheStopAcrossTheStreetIsLeftToThatStop() {
        Node platform = platform(52.04737, 20.44237, "name", "Reymonta");
        GtfsStop one = stop("reymonta-01", "01", "Reymonta", 52.0474105, 20.4424065);
        GtfsStop two = stop("reymonta-02", "02", "Reymonta", 52.0474688, 20.4429595);
        assertSame(platform, match(one, two));
        assertNull(match(two, one));
        assertSame(platform, match(two), "without another stop of that name it is the nearest one");
    }

    /** One stop mapped for both directions: the nearer stop of the feed gets it, and the other one a platform of its own. */
    @Test
    void aPlatformIsNotGivenToTwoStops() {
        Node platform = platform(52.0600, 20.4400);
        GtfsStop one = stop("a-01", "01", "A", 52.0600, 20.4397);
        GtfsStop two = stop("a-02", "02", "A", 52.0600, 20.4402);
        assertNull(match(one, two));
        assertSame(platform, match(two, one));
        platform.put("gtfs:stop_id", "a-01;a-02");
        assertSame(platform, match(one, two), "unless its tags say that it is the platform of both");
        assertSame(platform, match(two, one));
    }

    /** Kpt Pałaca: the platform nearest to both stops is that of the second one, the first one has its own further on. */
    @Test
    void theNextPlatformIsTakenWhenTheNearestIsNeededElsewhere() {
        Node east = platform(52.06785, 20.44099);
        Node west = platform(52.06810, 20.44120);
        GtfsStop first = stop("kpt-palaca-01", "01", "Kpt Pałaca", 52.0680114, 20.4406563);
        GtfsStop second = stop("kpt-palaca-02", "02", "Kpt Pałaca", 52.0678104, 20.4405258);
        assertSame(west, match(first, second));
        assertSame(east, match(second, first));
        assertSame(east, match(first));
    }

    /** The second stop has no platform in OSM: the first one keeps its own, and does not move on to a third one. */
    @Test
    void aStopKeepsThePlatformBesideIt() {
        Node own = platform(52.0600, 20.4400);
        platform(52.0600, 20.4394);
        GtfsStop first = stop("a", "", "A", 52.0600, 20.4399);
        GtfsStop second = stop("b", "", "B", 52.0600, 20.4406);
        assertSame(own, match(first, second));
        assertNull(match(second, first));
    }

    @Test
    void stopsAtTheSamePlaceShareThePlatform() {
        Node platform = platform(52.0600, 20.4400);
        GtfsStop one = stop("x1", "", "A", 52.0600, 20.4401);
        GtfsStop same = stop("y7", "", "A", 52.0600, 20.44012);
        assertSame(platform, match(one, same));
        assertSame(platform, match(same, one));
    }

    /** A platform mapped as an area with the pole beside it is one platform, not one for each side of the street. */
    @Test
    void theAreaOfANodeIsNotGivenToAnotherStop() {
        Node pole = platform(52.0600, 20.4400);
        org.openstreetmap.josm.data.osm.Way area = new org.openstreetmap.josm.data.osm.Way();
        Node a = new Node(new LatLon(52.06002, 20.43995));
        Node b = new Node(new LatLon(52.06002, 20.44005));
        ds.addPrimitive(a);
        ds.addPrimitive(b);
        area.setNodes(java.util.List.of(a, b));
        area.put("public_transport", "platform");
        ds.addPrimitive(area);
        GtfsStop one = stop("a-01", "", "A", 52.06005, 20.4400);
        GtfsStop two = stop("a-02", "", "B", 52.0597, 20.4400);
        assertSame(pole, match(one, two));
        assertNull(match(two, one));
    }

    /** The stop_code of every stop is 01 or 02, and was put in the reference tag of the stops that are mapped already. */
    @Test
    void aReferenceThatSeveralStopsHaveIsNone() {
        Node first = platform(52.0574, 20.4244, "ref", "02", "gtfs:stop_id", "piastowska-02");
        GtfsStop one = stop("piastowska-02", "02", "Piastowska", 52.0574109, 20.4244406);
        GtfsStop two = stop("wittenberga-02", "02", "Wittenberga", 52.055378, 20.427531);
        assertSame(first, match(one, two));
        assertNull(match(two, one));
        Node second = platform(52.0554, 20.4275);
        assertSame(second, match(two, one));
    }

    /** The stops table finds the platforms of its rows together too; a station there takes none away. */
    @Test
    void theRowsOfTheStopsTableAreStopsExceptTheStations() {
        var stops = GtfsRawTablesPanel.stopsOf(new DuckDbGtfsFeed.RawTableResult(
            java.util.List.of("stop_id", "stop_name", "osm_name", "stop_lat", "stop_lon", "location_type"),
            java.util.List.of(java.util.List.of("a", "A", "", "52.06", "20.44", ""),
                java.util.List.of("b", "B", "", "52.07", "20.45", "0"),
                java.util.List.of("s", "S", "", "52.06", "20.44", "1"))));
        org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of("a", "b"), java.util.List.copyOf(stops.keySet()));
        org.junit.jupiter.api.Assertions.assertEquals(20.45, stops.get("b").getLon());
    }

    @Test
    void theCheapestAssignmentIsFound() {
        org.junit.jupiter.api.Assertions.assertArrayEquals(new int[] {1, 0, 3},
            PlatformAssignment.cheapest(new double[][] {{24, 37, 99, 99}, {36, 59, 99, 99}, {1e9, 5, 99, 50}}));
    }
}
