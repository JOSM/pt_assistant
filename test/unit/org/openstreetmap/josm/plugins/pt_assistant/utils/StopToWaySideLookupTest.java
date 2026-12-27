// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopToWaySideLookup.SideFilter;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopToWaySideLookup.StopSide;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopToWaySideLookup.StopWayAssociation;

class StopToWaySideLookupTest {

    @Test
    void testBidirectionalLookupAndLeftRightSides() {
        DataSet ds = new DataSet();
        Node a = new Node(new LatLon(50.0000, 4.0000));
        Node b = new Node(new LatLon(50.0010, 4.0000));
        Way road = new Way();
        road.put("highway", "residential");
        road.addNode(a);
        road.addNode(b);

        // Northbound: East is RIGHT, West is LEFT
        Node rightStop = new Node(new LatLon(50.0005, 4.0001));
        rightStop.put("highway", "bus_stop");
        Node leftStop = new Node(new LatLon(50.0005, 3.9999));
        leftStop.put("highway", "bus_stop");

        ds.addPrimitive(a);
        ds.addPrimitive(b);
        ds.addPrimitive(road);
        ds.addPrimitive(rightStop);
        ds.addPrimitive(leftStop);

        StopToWaySideLookup lookup = new StopToWaySideLookup(ds);

        Optional<StopWayAssociation> assocRight = lookup.findWayForStop(rightStop);
        assertTrue(assocRight.isPresent());
        assertEquals(road, assocRight.get().way());
        assertEquals(StopSide.RIGHT, assocRight.get().side());

        Optional<StopWayAssociation> assocLeft = lookup.findWayForStop(leftStop);
        assertTrue(assocLeft.isPresent());
        assertEquals(road, assocLeft.get().way());
        assertEquals(StopSide.LEFT, assocLeft.get().side());

        List<StopWayAssociation> rightOnly = lookup.findStopsNearWay(road, SideFilter.RIGHT);
        assertEquals(1, rightOnly.size());
        assertEquals(rightStop, rightOnly.get(0).stop());

        List<StopWayAssociation> leftOnly = lookup.findStopsNearWay(road, SideFilter.LEFT);
        assertEquals(1, leftOnly.size());
        assertEquals(leftStop, leftOnly.get(0).stop());

        // Moving a stop out of range invalidates its cached association via DataSetListener
        rightStop.setCoor(new LatLon(50.0100, 4.0100));
        assertTrue(lookup.findWayForStop(rightStop).isEmpty());
    }

    @Test
    void testStopAreaResolutionPrefersStopPositionWay() {
        DataSet ds = new DataSet();
        Node a = new Node(new LatLon(50.0000, 4.0000));
        Node stopPos = new Node(new LatLon(50.0005, 4.0000));
        stopPos.put("public_transport", "stop_position");
        Node b = new Node(new LatLon(50.0010, 4.0000));
        Way road = new Way();
        road.put("highway", "residential");
        road.setNodes(List.of(a, stopPos, b));

        Node busStop = new Node(new LatLon(50.0005, 4.0001));
        busStop.put("highway", "bus_stop");

        Relation stopArea = new Relation();
        stopArea.put("type", "public_transport");
        stopArea.put("public_transport", "stop_area");
        stopArea.addMember(new RelationMember("stop", stopPos));
        stopArea.addMember(new RelationMember("platform", busStop));

        ds.addPrimitive(a);
        ds.addPrimitive(stopPos);
        ds.addPrimitive(b);
        ds.addPrimitive(road);
        ds.addPrimitive(busStop);
        ds.addPrimitive(stopArea);

        StopToWaySideLookup lookup = new StopToWaySideLookup(ds);
        Optional<StopWayAssociation> assoc = lookup.findWayForStop(busStop);
        assertTrue(assoc.isPresent());
        assertEquals(road, assoc.get().way());
        assertEquals(StopSide.RIGHT, assoc.get().side());
    }

    /** At 21:36 of the recording of 2026-12-27 20:40, undoing a new node ended in an exception. */
    @Test
    void aNodeOrWayThatIsTakenOutOfTheDataSetIsForgotten() {
        DataSet ds = new DataSet();
        Node a = new Node(new LatLon(50.0000, 4.0000));
        Node b = new Node(new LatLon(50.0010, 4.0000));
        Way road = new Way();
        road.put("highway", "residential");
        Node stop = new Node(new LatLon(50.0005, 4.0001));
        stop.put("highway", "bus_stop");
        Node otherStop = new Node(new LatLon(50.0006, 4.0001));
        otherStop.put("highway", "bus_stop");
        List.of(a, b, stop, otherStop).forEach(ds::addPrimitive);
        road.setNodes(List.of(a, b));
        ds.addPrimitive(road);

        StopToWaySideLookup lookup = new StopToWaySideLookup(ds);
        assertEquals(2, lookup.findStopsNearWay(road, SideFilter.RIGHT).size());
        assertTrue(lookup.findWayForStop(otherStop).isPresent());

        ds.removePrimitive(stop);
        assertEquals(List.of(otherStop), lookup.findStopsNearWay(road, SideFilter.RIGHT).stream()
            .map(StopWayAssociation::stop).toList());

        ds.removePrimitive(road);
        assertTrue(lookup.findWayForStop(otherStop).isEmpty());
    }
}
