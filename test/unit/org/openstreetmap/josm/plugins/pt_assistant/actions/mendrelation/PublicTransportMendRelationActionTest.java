// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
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
}
