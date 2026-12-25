// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;

/** Tests the query of {@link StopSurroundingsFetcher}. */
class StopSurroundingsFetcherTest {

    @Test
    void stopsGoByIdAndNewOnesByPlace() {
        Node known = new Node(12, 1);
        known.setCoor(new LatLon(50, 4));
        String query = StopSurroundingsFetcher.query(List.of(known, new Way(34, 1), new Node(new LatLon(50.5, 4.5))), 200, 15);
        assertTrue(query.contains("node(id:12);"), query);
        assertTrue(query.contains("way(id:34);"), query);
        assertTrue(query.contains("(around:200,50.5000000,4.5000000)"), query);
        assertTrue(query.contains("nwr(around.stops:15)[amenity"), query);
        assertFalse(query.contains("%"), query);
    }
}
