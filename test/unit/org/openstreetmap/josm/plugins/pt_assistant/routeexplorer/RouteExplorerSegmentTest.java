// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.routeexplorer;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RouteExplorer.RouteSegment;

class RouteExplorerSegmentTest {

    @Test
    void testExtractSegmentsFromComposedSubRelations() {
        DataSet ds = new DataSet();
        Node n1 = new Node(new LatLon(50.0, 4.0));
        Node n2 = new Node(new LatLon(50.001, 4.0));
        Node n3 = new Node(new LatLon(50.002, 4.0));
        Way w1 = new Way();
        w1.addNode(n1);
        w1.addNode(n2);
        Way w2 = new Way();
        w2.addNode(n2);
        w2.addNode(n3);
        ds.addPrimitive(n1);
        ds.addPrimitive(n2);
        ds.addPrimitive(n3);
        ds.addPrimitive(w1);
        ds.addPrimitive(w2);

        Relation seg1 = new Relation();
        seg1.put("type", "route");
        seg1.put("route", "bus");
        seg1.put("name", "Seg A");
        seg1.addMember(new RelationMember("", w1));

        Relation seg2 = new Relation();
        seg2.put("type", "route");
        seg2.put("route", "bus");
        seg2.put("name", "Seg B");
        seg2.addMember(new RelationMember("", w2));

        Relation parent = new Relation();
        parent.put("type", "route");
        parent.put("route", "bus");
        parent.addMember(new RelationMember("", seg1));
        parent.addMember(new RelationMember("", seg2));
        ds.addPrimitive(seg1);
        ds.addPrimitive(seg2);
        ds.addPrimitive(parent);

        List<RouteSegment> segments = RouteExplorer.extractSegments(parent);
        assertEquals(2, segments.size());
        assertEquals(List.of(w1), segments.get(0).ways());
        assertEquals(List.of(w2), segments.get(1).ways());
        assertEquals("Segment 1/2: Seg A", segments.get(0).label(0, 2));
        assertEquals(2, RouteExplorer.collectWayMembers(parent).size());
    }

    @Test
    void testExtractSegmentsSplitsFlatWaysAtGaps() {
        DataSet ds = new DataSet();
        Node n1 = new Node(new LatLon(50.0, 4.0));
        Node n2 = new Node(new LatLon(50.001, 4.0));
        Node n3 = new Node(new LatLon(50.002, 4.0));
        Node n4 = new Node(new LatLon(50.010, 4.0));
        Node n5 = new Node(new LatLon(50.011, 4.0));
        Way w1 = new Way();
        w1.addNode(n1);
        w1.addNode(n2);
        Way w2 = new Way();
        w2.addNode(n2);
        w2.addNode(n3);
        Way w3 = new Way();
        w3.addNode(n4);
        w3.addNode(n5);
        ds.addPrimitive(n1);
        ds.addPrimitive(n2);
        ds.addPrimitive(n3);
        ds.addPrimitive(n4);
        ds.addPrimitive(n5);
        ds.addPrimitive(w1);
        ds.addPrimitive(w2);
        ds.addPrimitive(w3);

        Relation flat = new Relation();
        flat.put("type", "route");
        flat.put("route", "bus");
        flat.addMember(new RelationMember("", w1));
        flat.addMember(new RelationMember("", w2));
        flat.addMember(new RelationMember("", w3));
        ds.addPrimitive(flat);

        List<RouteSegment> segments = RouteExplorer.extractSegments(flat);
        assertEquals(2, segments.size());
        assertEquals(List.of(w1, w2), segments.get(0).ways());
        assertEquals(List.of(w3), segments.get(1).ways());
    }

    @Test
    void testExtractSegmentsSplitsConnectedFlatWaysAtStops() {
        DataSet ds = new DataSet();
        Node s1 = new Node(new LatLon(50.0, 4.0));
        s1.put("public_transport", "stop_position");
        Node nMid = new Node(new LatLon(50.001, 4.0));
        Node s2 = new Node(new LatLon(50.002, 4.0));
        s2.put("public_transport", "stop_position");
        Node s3 = new Node(new LatLon(50.003, 4.0));
        s3.put("public_transport", "stop_position");

        Way w1 = new Way();
        w1.addNode(s1);
        w1.addNode(nMid);
        Way w2 = new Way();
        w2.addNode(nMid);
        w2.addNode(s2);
        Way w3 = new Way();
        w3.addNode(s2);
        w3.addNode(s3);

        ds.addPrimitive(s1);
        ds.addPrimitive(nMid);
        ds.addPrimitive(s2);
        ds.addPrimitive(s3);
        ds.addPrimitive(w1);
        ds.addPrimitive(w2);
        ds.addPrimitive(w3);

        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.addMember(new RelationMember("stop", s1));
        route.addMember(new RelationMember("stop", s2));
        route.addMember(new RelationMember("stop", s3));
        route.addMember(new RelationMember("", w1));
        route.addMember(new RelationMember("", w2));
        route.addMember(new RelationMember("", w3));
        ds.addPrimitive(route);

        List<RouteSegment> segments = RouteExplorer.extractSegments(route);
        assertEquals(2, segments.size());
        assertEquals(List.of(w1, w2), segments.get(0).ways());
        assertEquals(List.of(w3), segments.get(1).ways());
    }
}
