// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;

class RouteMembersTest {

    private static Way way(String... tags) {
        Way w = new Way(1, 1);
        Node a = new Node(1, 1);
        a.setCoor(new LatLon(51, 4));
        Node b = new Node(2, 1);
        b.setCoor(new LatLon(51, 4.001));
        w.setNodes(List.of(a, b));
        for (int i = 0; i < tags.length; i += 2) {
            w.put(tags[i], tags[i + 1]);
        }
        return w;
    }

    @Test
    void aPlatformMappedAsAWayIsAStopAndNoItinerary() {
        RelationMember platformWay = new RelationMember("platform", way("highway", "platform"));
        RelationMember street = new RelationMember("", way("highway", "residential"));
        assertTrue(RouteMembers.isStopOrPlatform(platformWay));
        assertFalse(RouteMembers.isItineraryWay(platformWay));
        assertTrue(RouteMembers.isItineraryWay(street));
    }

    @Test
    void itineraryWaysGoAfterAllStopsAndPlatforms() {
        RelationMember platformWay = new RelationMember("platform", way("highway", "platform"));
        RelationMember street = new RelationMember("", way("highway", "residential"));
        List<RelationMember> members = List.of(new RelationMember("platform", way("highway", "platform")), street,
            platformWay);
        assertEquals(3, RouteMembers.indexAfterStops(members));
        assertEquals(3, RouteMembers.itineraryInsertionIndex(members, 1), "not between the stops");
        assertEquals(5, RouteMembers.itineraryInsertionIndex(members, 5));
        assertEquals(1, RouteMembers.firstItineraryWay(members));
        assertEquals(1, RouteMembers.lastItineraryWay(members));
    }
}
