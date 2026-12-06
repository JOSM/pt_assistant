// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.awt.Color;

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
}
