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

    /** One stop mapped for both directions, about as far from both. */
    @Test
    void aPlatformBetweenTwoStopsIsThatOfBoth() {
        Node platform = platform(52.0600, 20.4400);
        GtfsStop one = stop("a-01", "01", "A", 52.0600, 20.4397);
        GtfsStop two = stop("a-02", "02", "A", 52.0600, 20.4402);
        assertSame(platform, match(one, two));
        assertSame(platform, match(two, one));
    }
}
