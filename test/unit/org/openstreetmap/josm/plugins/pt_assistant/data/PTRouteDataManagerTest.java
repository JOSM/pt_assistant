// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;

class PTRouteDataManagerTest {

    @Test
    void keepsConsecutiveSameNamedPlatformsAndPairsTheSecondWithItsStopPosition() {
        Node firstPlatform = stopElement("platform", 0);
        Node secondPlatform = stopElement("platform", 0.001);
        Node stopPosition = stopElement("stop_position", 0.001);
        Relation route = new Relation();
        route.setMembers(List.of(
                new RelationMember("platform", firstPlatform),
                new RelationMember("platform", secondPlatform),
                new RelationMember("stop", stopPosition)));

        PTRouteDataManager routeData = new PTRouteDataManager(route);
        assertEquals(2, routeData.getPTStops().size());
        assertSame(firstPlatform, routeData.getFirstStop().getPlatform());
        assertSame(secondPlatform, routeData.getLastStop().getPlatform());
        assertSame(stopPosition, routeData.getLastStop().getStopPosition());
    }

    @Test
    void aMissingTagLeavesNoSpaceInTheComposedName() {
        Relation route = new Relation();
        route.put("from", "Central  Station");
        route.put("to", "Market");
        assertEquals("Central Station - Market", new PTRouteDataManager(route).getComposedName());
        route.put("operator", "TestLines");
        assertEquals("TestLines Central Station - Market", new PTRouteDataManager(route).getComposedName());
    }

    private static Node stopElement(String type, double longitude) {
        Node node = new Node(new LatLon(0, longitude));
        node.put("public_transport", type);
        node.put("name", "Central");
        return node;
    }
}
