// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;

class PublicTransportMendRelationActionTest {
    @Test
    void continuesFromOptionBAtAnInteriorJunctionOnADownloadedOneWay() {
        Node entry = new Node(new LatLon(50.8884127, 4.7042645));
        Node before = new Node(new LatLon(50.8884305, 4.7042065));
        Node between = new Node(new LatLon(50.8883445, 4.7044867));
        Node after = new Node(new LatLon(50.8882219, 4.7047958));
        Way downloaded = new Way();
        downloaded.setNodes(List.of(before, entry, between, after));
        downloaded.put("highway", "tertiary");
        downloaded.put("oneway", "yes");
        Way target = new Way();
        target.setNodes(List.of(after, new Node(new LatLon(50.8881, 4.7049))));
        Relation bus = new Relation();
        bus.put("route", "bus");

        assertTrue(PublicTransportMendRelationAction.frontierBounds(entry).contains(between.getCoor()));
        List<Way> pieces = PublicTransportMendRelationAction.previewPieces(downloaded, entry, target);
        assertEquals(2, pieces.size());
        assertFalse(PublicTransportMendRelationAction.checkOneWaySatisfiability(bus, pieces.get(0), entry));
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(bus, pieces.get(1), entry));
        assertEquals(List.of(entry, between, after), pieces.get(1).getNodes());
        assertEquals(List.of(before, entry, between, after), downloaded.getNodes());
    }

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
    void psvEncompassesBusTrolleybusAndTramInRestrictionsAndOneway() {
        DataSet data = new DataSet();
        Node a = new Node();
        Node via = new Node();
        Node b = new Node();
        Way from = new Way();
        from.setNodes(List.of(a, via));
        Way to = new Way();
        to.setNodes(List.of(via, b));
        Relation restriction = new Relation();
        restriction.put("type", "restriction");
        restriction.put("restriction", "no_left_turn");
        restriction.put("except", "bicycle; psv");
        restriction.addMember(new RelationMember("from", from));
        restriction.addMember(new RelationMember("via", via));
        restriction.addMember(new RelationMember("to", to));
        data.addPrimitive(a);
        data.addPrimitive(via);
        data.addPrimitive(b);
        data.addPrimitive(from);
        data.addPrimitive(to);
        data.addPrimitive(restriction);

        for (String mode : List.of("bus", "trolleybus", "tram")) {
            Relation route = new Relation();
            route.put("route", mode);
            assertNull(PublicTransportMendRelationAction.violatedRestriction(route, to, from, via));
        }

        Relation train = new Relation();
        train.put("route", "train");
        assertEquals("no_left_turn restriction violated",
                PublicTransportMendRelationAction.violatedRestriction(train, to, from, via));

        restriction.remove("except");
        restriction.put("type", "restriction:psv");
        restriction.put("restriction:psv", "no_left_turn");
        for (String mode : List.of("bus", "trolleybus", "tram")) {
            Relation route = new Relation();
            route.put("route", mode);
            assertEquals("no_left_turn restriction violated",
                    PublicTransportMendRelationAction.violatedRestriction(route, to, from, via));
        }

        from.put("oneway:psv", "yes");
        for (String mode : List.of("bus", "trolleybus", "tram")) {
            Relation route = new Relation();
            route.put("route", mode);
            assertFalse(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, from, via));
        }
    }
}
