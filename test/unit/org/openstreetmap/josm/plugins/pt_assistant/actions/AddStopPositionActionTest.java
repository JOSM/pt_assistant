// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;

class AddStopPositionActionTest {

    @Test
    void findSplittableParentWayPrefersUnsplitPTRouteWay() {
        DataSet ds = new DataSet();
        Node a = new Node(new LatLon(50.0, 4.0));
        Node stopPos = new Node(new LatLon(50.001, 4.0));
        Node b = new Node(new LatLon(50.002, 4.0));
        Node side = new Node(new LatLon(50.001, 4.001));
        ds.addPrimitive(a);
        ds.addPrimitive(stopPos);
        ds.addPrimitive(b);
        ds.addPrimitive(side);

        // Already split at stopPos (stopPos is endpoint)
        Way sideWay = new Way();
        sideWay.setNodes(List.of(stopPos, side));
        sideWay.put("highway", "residential");

        // Unsplit PT route way containing stopPos as an interior node
        Way ptWay = new Way();
        ptWay.setNodes(List.of(a, stopPos, b));
        ptWay.put("highway", "residential");

        ds.addPrimitive(sideWay);
        ds.addPrimitive(ptWay);

        Relation bus = new Relation();
        bus.put("type", "route");
        bus.put("route", "bus");
        bus.addMember(new RelationMember("", ptWay));
        ds.addPrimitive(bus);

        assertEquals(ptWay, AddStopPositionAction.findSplittableParentWay(stopPos));
    }

    @Test
    void removeStubFromRouteRemovesDisconnectedOuterStubEvenWhenReversed() {
        DataSet ds = new DataSet();
        Node outerStubEnd = new Node(new LatLon(50.0, 4.0));
        Node stopPos = new Node(new LatLon(50.001, 4.0));
        Node junction = new Node(new LatLon(50.002, 4.0));
        Node nextEnd = new Node(new LatLon(50.003, 4.0));
        ds.addPrimitive(outerStubEnd);
        ds.addPrimitive(stopPos);
        ds.addPrimitive(junction);
        ds.addPrimitive(nextEnd);

        Way innerConnected = new Way();
        innerConnected.setNodes(List.of(stopPos, junction));
        Way outerStub = new Way();
        outerStub.setNodes(List.of(outerStubEnd, stopPos));
        Way nextWay = new Way();
        nextWay.setNodes(List.of(junction, nextEnd));
        ds.addPrimitive(innerConnected);
        ds.addPrimitive(outerStub);
        ds.addPrimitive(nextWay);

        // Simulate reversed split order where innerConnected is at index 0 and outerStub at index 1
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.addMember(new RelationMember("", innerConnected));
        route.addMember(new RelationMember("", outerStub));
        route.addMember(new RelationMember("", nextWay));
        ds.addPrimitive(route);

        AddStopPositionAction.removeStubFromRoute(route, innerConnected, outerStub, true);

        assertEquals(2, route.getMembersCount());
        assertTrue(route.getMemberPrimitivesList().contains(innerConnected));
        assertTrue(route.getMemberPrimitivesList().contains(nextWay));
        assertFalse(route.getMemberPrimitivesList().contains(outerStub));
    }
}
