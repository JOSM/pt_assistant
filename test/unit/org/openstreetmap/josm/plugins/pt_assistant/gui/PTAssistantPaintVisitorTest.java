package org.openstreetmap.josm.plugins.pt_assistant.gui;


import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Point;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;


class PTAssistantPaintVisitorTest {

    @Test
    void testRouteRefTagComparator() {
        final Comparator<String> c = new PTAssistantPaintVisitor.RefTagComparator();
        assertEquals(0, c.compare("", ""));
        assertEquals(0, c.compare(null, ""));
        assertEquals(0, c.compare("", null));
        assertEquals(0, c.compare(null, null));

        assertTrue(c.compare(null, "1") < 0);
        assertTrue(c.compare("1", null) > 0);

        assertTrue(c.compare("1", "a") < 0);
        assertTrue(c.compare("a", "1") > 0);

        assertEquals(0, c.compare("ABC", "ABC"));
        assertEquals(0, c.compare("1", "1"));
        assertEquals(0, c.compare("42", "42"));

        final List<String> listToSort = Arrays.asList("ABC", "1", "123", "42", "123a", "5Ä", "Ä5", "19999999999", "54321", "");
        listToSort.sort(c);

        assertEquals(Arrays.asList("", "1", "5Ä", "42", "123", "123a", "54321", "19999999999", "ABC", "Ä5"), listToSort);
    }

    @Test
    void theLabelsOfAllStopsAreDrawnOncePerPassAfterTheRoutesAndAgainWhenTheVisitorIsReused() {
        java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(10, 10,
            java.awt.image.BufferedImage.TYPE_INT_ARGB);
        PTAssistantPaintVisitor visitor = new PTAssistantPaintVisitor(image.createGraphics(), null);
        // every route of a pass asks for them, and they are due once
        visitor.requestAllStopRefLabels();
        visitor.requestAllStopRefLabels();
        assertTrue(visitor.takeAllStopRefLabelsDue());
        assertFalse(visitor.takeAllStopRefLabelsDue(), "and then not again");
        // a pass draws them at its end, so that nothing is due after it
        visitor.requestAllStopRefLabels();
        visitor.visitPrimitives(java.util.Set.of());
        assertFalse(visitor.takeAllStopRefLabelsDue(), "the pass drew them");
    }

    /** Whatever the view for public transport is, and also when the validator does not check them. */
    @Test
    void aBicycleRouteIsDrawnInEveryView() {
        DataSet data = new DataSet();
        Node a = new Node(new LatLon(50.6, 4.5));
        Node b = new Node(new LatLon(50.6, 4.51));
        Way way = new Way();
        way.put("highway", "cycleway");
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bicycle");
        List.of(a, b).forEach(data::addPrimitive);
        way.setNodes(List.of(a, b));
        data.addPrimitive(way);
        route.addMember(new RelationMember("", way));
        data.addPrimitive(route);
        List<Node> drawn = new ArrayList<>();
        PTAssistantPaintVisitor visitor = new PTAssistantPaintVisitor(null, null) {
            @Override
            protected void drawSegment(Node n1, Node n2, Color color, int oneway, boolean revisit) {
                drawn.addAll(List.of(n1, n2));
            }
        };
        PTViewMode before = PTProperties.getPaintViewMode();
        try {
            for (PTViewMode mode : PTViewMode.values()) {
                PTProperties.setPaintViewMode(mode);
                drawn.clear();
                visitor.visitPrimitives(List.of(route));
                assertEquals(List.of(a, b), drawn, mode.name());
            }
        } finally {
            PTProperties.setPaintViewMode(before);
        }
    }

    @Test
    void onlyTheStopsInViewGetALabel() {
        DataSet data = new DataSet();
        Node inView = new Node(new LatLon(50.5, 4.5));
        inView.put("highway", "bus_stop");
        Node elsewhere = new Node(new LatLon(51.5, 4.5));
        elsewhere.put("highway", "bus_stop");
        Node tree = new Node(new LatLon(50.5, 4.6));
        tree.put("natural", "tree");
        Way platform = new Way();
        platform.put("public_transport", "platform");
        Node a = new Node(new LatLon(50.6, 4.5));
        Node b = new Node(new LatLon(50.6, 4.51));
        List.of(inView, elsewhere, tree, a, b).forEach(data::addPrimitive);
        platform.setNodes(List.of(a, b));
        data.addPrimitive(platform);
        assertEquals(java.util.Set.of(inView, platform),
            java.util.Set.copyOf(PTAssistantPaintVisitor.stopsIn(data, new BBox(4, 50, 5, 51))));
    }

    @Test
    void testShouldShowLabelsRespectsConfiguredZoomScale() {
        assertFalse(PTProperties.HIDE_LABELS_ABOVE_SCALE.getDefaultValue());
        assertEquals(0.7, PTProperties.LABEL_MAX_SCALE.getDefaultValue(), 1e-6);

        assertTrue(PTAssistantPaintVisitor.shouldShowLabels(0.5, true, 0.7));
        assertFalse(PTAssistantPaintVisitor.shouldShowLabels(0.7, true, 0.7));
        assertFalse(PTAssistantPaintVisitor.shouldShowLabels(1.5, true, 0.7));
        assertFalse(PTAssistantPaintVisitor.shouldShowLabels(0.1, true, 0.0));

        assertTrue(PTAssistantPaintVisitor.shouldShowLabels(2.0, true, 5.0));
        assertTrue(PTAssistantPaintVisitor.shouldShowLabels(10.0, false, 0.7));
    }

    @Test
    void testResolveWayOneway() {
        Way twoWay = new Way();
        twoWay.put("highway", "residential");
        assertEquals(0, PTAssistantPaintVisitor.resolveWayOneway(twoWay));

        Way oneway = new Way();
        oneway.put("highway", "residential");
        oneway.put("oneway", "yes");
        assertEquals(1, PTAssistantPaintVisitor.resolveWayOneway(oneway));

        oneway.put("oneway:bus", "no");
        assertEquals(2, PTAssistantPaintVisitor.resolveWayOneway(oneway));

        oneway.put("oneway", "no");
        assertEquals(0, PTAssistantPaintVisitor.resolveWayOneway(oneway));

        Way roundabout = new Way();
        roundabout.put("junction", "roundabout");
        assertEquals(1, PTAssistantPaintVisitor.resolveWayOneway(roundabout));
        roundabout.put("oneway:psv", "no");
        assertEquals(2, PTAssistantPaintVisitor.resolveWayOneway(roundabout));

        Way reversed = new Way();
        reversed.put("oneway", "-1");
        assertEquals(-1, PTAssistantPaintVisitor.resolveWayOneway(reversed));
        reversed.put("oneway:bus", "no");
        assertEquals(-2, PTAssistantPaintVisitor.resolveWayOneway(reversed));
    }

    @Test
    void testBuildOnewayTriangleIsCenteredAndDirectional() {
        Point p1 = new Point(0, 0);
        Point p2 = new Point(100, 0);

        int[][] forward = PTAssistantPaintVisitor.buildOnewayTriangle(p1, p2, 1);
        assertArrayEquals(new int[] { 44, 44, 56 }, forward[0]);
        assertArrayEquals(new int[] { 6, -6, 0 }, forward[1]);

        int[][] reverse = PTAssistantPaintVisitor.buildOnewayTriangle(p1, p2, -1);
        assertArrayEquals(new int[] { 56, 56, 44 }, reverse[0]);
        assertArrayEquals(new int[] { -6, 6, 0 }, reverse[1]);

        int[][] diamondForward = PTAssistantPaintVisitor.buildOnewayTriangle(p1, p2, 1, true);
        int[][] diamondBackward = PTAssistantPaintVisitor.buildOnewayTriangle(p1, p2, -1, true);
        assertArrayEquals(new int[] { 50, 50, 60 }, diamondForward[0]);
        assertArrayEquals(new int[] { 6, -6, 0 }, diamondForward[1]);
        assertArrayEquals(new int[] { 50, 50, 40 }, diamondBackward[0]);
        assertArrayEquals(new int[] { -6, 6, 0 }, diamondBackward[1]);
    }
}
