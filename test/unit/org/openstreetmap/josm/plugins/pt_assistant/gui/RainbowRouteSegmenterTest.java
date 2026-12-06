// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.awt.Color;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.gui.RainbowRouteSegmenter.RainbowPlan;

class RainbowRouteSegmenterTest {

    @Test
    void testSegmentAssignsDistinctStopHuesAndInterpolatesWaysBetweenStops() {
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

        RainbowPlan plan = RainbowRouteSegmenter.segment(route);
        assertEquals(3, plan.stops().size());
        assertEquals(3, plan.ways().size());

        // Stops progress along the rainbow
        assertNotEquals(plan.stops().get(0).color(), plan.stops().get(1).color());
        assertNotEquals(plan.stops().get(1).color(), plan.stops().get(2).color());

        // w1 and w2 belong to interval [stop0, stop1], w3 belongs to interval [stop1, stop2]
        assertEquals(0, plan.ways().get(0).intervalIndex());
        assertEquals(0, plan.ways().get(1).intervalIndex());
        assertEquals(1, plan.ways().get(2).intervalIndex());
        assertNotEquals(plan.ways().get(0).color(), plan.ways().get(1).color());
    }

    @Test
    void testComposedSharedSegmentsGetDistinctColorsPerSegment() {
        DataSet ds = new DataSet();
        Node s1 = new Node(new LatLon(50.0, 4.0));
        s1.put("public_transport", "stop_position");
        Node nMid = new Node(new LatLon(50.001, 4.0));
        Node s2 = new Node(new LatLon(50.002, 4.0));
        s2.put("public_transport", "stop_position");

        Way w1 = new Way();
        w1.addNode(s1);
        w1.addNode(nMid);
        Way w2 = new Way();
        w2.addNode(nMid);
        w2.addNode(s2);

        ds.addPrimitive(s1);
        ds.addPrimitive(nMid);
        ds.addPrimitive(s2);
        ds.addPrimitive(w1);
        ds.addPrimitive(w2);

        Relation seg1 = new Relation();
        seg1.put("type", "route");
        seg1.put("route", "bus");
        seg1.addMember(new RelationMember("", w1));

        Relation seg2 = new Relation();
        seg2.put("type", "route");
        seg2.put("route", "bus");
        seg2.addMember(new RelationMember("", w2));

        Relation parent = new Relation();
        parent.put("type", "route");
        parent.put("route", "bus");
        parent.addMember(new RelationMember("stop", s1));
        parent.addMember(new RelationMember("stop", s2));
        parent.addMember(new RelationMember("", seg1));
        parent.addMember(new RelationMember("", seg2));

        ds.addPrimitive(seg1);
        ds.addPrimitive(seg2);
        ds.addPrimitive(parent);

        RainbowPlan plan = RainbowRouteSegmenter.segment(parent);
        assertEquals(2, plan.stops().size());
        assertEquals(2, plan.ways().size());
        assertNotEquals(plan.ways().get(0).color(), plan.ways().get(1).color());
    }

    @Test
    void testInterpolateColorEndpoints() {
        Color a = new Color(0, 100, 200);
        Color b = new Color(200, 100, 0);
        assertEquals(a, RainbowRouteSegmenter.interpolateColor(a, b, 0.0));
        assertEquals(b, RainbowRouteSegmenter.interpolateColor(a, b, 1.0));
        assertEquals(new Color(100, 100, 100), RainbowRouteSegmenter.interpolateColor(a, b, 0.5));
    }

    @Test
    void testOppositeContrastColorRotatesHueByHalfTurn() {
        Color red = Color.getHSBColor(0.0f, 0.9f, 0.9f);
        Color opposite = RainbowRouteSegmenter.oppositeContrastColor(red);
        float[] hsb = Color.RGBtoHSB(opposite.getRed(), opposite.getGreen(), opposite.getBlue(), null);
        assertEquals(0.5f, hsb[0], 0.02f);
    }

    @Test
    void testAlternatingStyleAlternatesConsecutiveSegmentColors() {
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

        RainbowPlan alt = RainbowRouteSegmenter.segment(route, RainbowSegmentStyle.ALTERNATING);
        assertEquals(3, alt.ways().size());
        assertEquals(alt.ways().get(0).color(), alt.ways().get(1).color());
        assertNotEquals(alt.ways().get(1).color(), alt.ways().get(2).color());
    }

    @Test
    void testAlternatingStyleAlternatesAcrossSharedRouteBundleSegments() {
        DataSet ds = new DataSet();
        Node s1 = new Node(new LatLon(50.0, 4.0));
        s1.put("public_transport", "stop_position");
        Node n1 = new Node(new LatLon(50.001, 4.0));
        Node n2 = new Node(new LatLon(50.002, 4.0));
        Node n3 = new Node(new LatLon(50.003, 4.0));
        Node n4 = new Node(new LatLon(50.004, 4.0));
        Node s2 = new Node(new LatLon(50.005, 4.0));
        s2.put("public_transport", "stop_position");

        Way w1 = new Way();
        w1.setNodes(List.of(s1, n1));
        Way w2 = new Way();
        w2.setNodes(List.of(n1, n2));
        Way w3 = new Way();
        w3.setNodes(List.of(n2, n3));
        Way w4 = new Way();
        w4.setNodes(List.of(n3, n4));
        Way w5 = new Way();
        w5.setNodes(List.of(n4, s2));

        ds.addPrimitive(s1);
        ds.addPrimitive(n1);
        ds.addPrimitive(n2);
        ds.addPrimitive(n3);
        ds.addPrimitive(n4);
        ds.addPrimitive(s2);
        ds.addPrimitive(w1);
        ds.addPrimitive(w2);
        ds.addPrimitive(w3);
        ds.addPrimitive(w4);
        ds.addPrimitive(w5);

        Relation r1 = new Relation();
        r1.put("type", "route");
        r1.put("route", "bus");
        r1.addMember(new RelationMember("stop", s1));
        r1.addMember(new RelationMember("stop", s2));
        r1.addMember(new RelationMember("", w1));
        r1.addMember(new RelationMember("", w2));
        r1.addMember(new RelationMember("", w3));
        r1.addMember(new RelationMember("", w4));
        r1.addMember(new RelationMember("", w5));

        Relation r2 = new Relation();
        r2.put("type", "route");
        r2.put("route", "bus");
        r2.addMember(new RelationMember("", w1));
        r2.addMember(new RelationMember("", w2));
        r2.addMember(new RelationMember("", w4));
        r2.addMember(new RelationMember("", w5));

        ds.addPrimitive(r1);
        ds.addPrimitive(r2);

        Map<Way, List<Relation>> bundles = SpiderOffsetCalculator.collectWayBundles(List.of(r1, r2));
        RainbowPlan plan = RainbowRouteSegmenter.segment(r1, RainbowSegmentStyle.ALTERNATING, bundles);

        assertEquals(5, plan.ways().size());
        // [w1, w2] shared by {r1, r2} -> bundle segment 0
        assertEquals(plan.ways().get(0).color(), plan.ways().get(1).color());
        // [w3] only r1 -> bundle segment 1 (alternates!)
        assertNotEquals(plan.ways().get(1).color(), plan.ways().get(2).color());
        // [w4, w5] shared by {r1, r2} again -> bundle segment 2 (alternates back!)
        assertNotEquals(plan.ways().get(2).color(), plan.ways().get(3).color());
        assertEquals(plan.ways().get(3).color(), plan.ways().get(4).color());
        assertEquals(plan.ways().get(0).color(), plan.ways().get(3).color());
    }
}
