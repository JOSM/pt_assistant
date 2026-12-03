// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;

class PublicTransportMendRelationActionTest {
    @Test
    void checksTravelDirectionOnlyWhenTheWayHasARestriction() {
        Relation route = new Relation();
        route.put("route", "bus");
        Node first = new Node();
        Node last = new Node();
        Way way = new Way();
        way.setNodes(List.of(first, last));

        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, way, first));
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, way, last));

        way.put("oneway", "yes");
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, way, first));
        assertFalse(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, way, last));

        way.put("oneway:bus", "no");
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, way, last));

        way.remove("oneway:bus");
        way.put("oneway", "-1");
        assertFalse(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, way, first));
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, way, last));
    }

    @Test
    void busExceptionOverridesPsvRestrictionForBus() {
        Relation route = new Relation();
        route.put("route", "bus");
        Node first = new Node();
        Node last = new Node();
        Way way = new Way();
        way.setNodes(List.of(first, last));
        way.put("oneway", "yes");
        way.put("oneway:psv", "yes");

        assertFalse(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, way, last));
        way.put("oneway:bus", "no");
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, way, last));
    }

    @Test
    void busExceptionPreservesBothOnewayDirectionsAndSupportsUndo() {
        DataSet dataSet = new DataSet();
        Node first = new Node(new LatLon(50, 4));
        Node last = new Node(new LatLon(50, 4.001));
        dataSet.addPrimitive(first);
        dataSet.addPrimitive(last);
        Way forward = new Way();
        forward.setNodes(List.of(first, last));
        forward.put("oneway", "yes");
        forward.put("oneway:bus", "yes");
        forward.put("highway", "residential");
        dataSet.addPrimitive(forward);
        Way reverse = new Way();
        reverse.setNodes(List.of(first, last));
        reverse.put("oneway", "-1");
        dataSet.addPrimitive(reverse);
        Relation route = new Relation();
        route.put("route", "bus");
        List<RelationMember> members = List.of(new RelationMember("", forward), new RelationMember("", reverse));
        route.setMembers(members);
        dataSet.addPrimitive(route);
        boolean routeWasModified = route.isModified();

        Command command = PublicTransportMendRelationAction.createBusOnewayExceptionCommand(List.of(forward, reverse));
        assertTrue(command.executeCommand());
        assertEquals("yes", forward.get("oneway"));
        assertEquals("-1", reverse.get("oneway"));
        assertEquals("no", forward.get("oneway:bus"));
        assertEquals("no", reverse.get("oneway:bus"));
        assertEquals("residential", forward.get("highway"));
        assertEquals(members, route.getMembers());
        assertEquals(routeWasModified, route.isModified());

        command.undoCommand();
        assertEquals("yes", forward.get("oneway"));
        assertEquals("-1", reverse.get("oneway"));
        assertEquals("yes", forward.get("oneway:bus"));
        assertNull(reverse.get("oneway:bus"));
        assertEquals(members, route.getMembers());
    }

    @Test
    void offersBusExceptionOnlyForBusRoutesWithOnewayConflict() {
        Relation route = new Relation();
        String conflict = "vehicle travels against oneway restriction";
        route.put("route", "bus");
        assertTrue(PublicTransportMendRelationAction.canAddBusOnewayException(route, conflict));
        assertFalse(PublicTransportMendRelationAction.canAddBusOnewayException(route, "unconnected ways"));
        assertFalse(PublicTransportMendRelationAction.canAddBusOnewayException(route, null));

        for (String mode : List.of("tram", "trolleybus", "bicycle")) {
            route.put("route", mode);
            assertFalse(PublicTransportMendRelationAction.canAddBusOnewayException(route, conflict));
        }
    }
}
