// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.openstreetmap.josm.plugins.pt_assistant.gui.SpiderOffsetCalculator.OffsetPoint;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;

class SpiderOffsetCalculatorTest {

    @Test
    void testLaneOffsetCentering() {
        assertEquals(0.0, SpiderOffsetCalculator.laneOffset(0, 1, 6.0), 1e-6);
        assertEquals(-3.0, SpiderOffsetCalculator.laneOffset(0, 2, 6.0), 1e-6);
        assertEquals(3.0, SpiderOffsetCalculator.laneOffset(1, 2, 6.0), 1e-6);
        assertEquals(-6.0, SpiderOffsetCalculator.laneOffset(0, 3, 6.0), 1e-6);
        assertEquals(0.0, SpiderOffsetCalculator.laneOffset(1, 3, 6.0), 1e-6);
        assertEquals(6.0, SpiderOffsetCalculator.laneOffset(2, 3, 6.0), 1e-6);
    }

    @Test
    void testOffsetPolylinePerpendicular() {
        List<OffsetPoint> line = List.of(new OffsetPoint(0, 0), new OffsetPoint(10, 0));
        List<OffsetPoint> shifted = SpiderOffsetCalculator.offsetPolyline(line, 5.0);
        assertEquals(2, shifted.size());
        assertEquals(0.0, shifted.get(0).x(), 1e-6);
        assertEquals(5.0, shifted.get(0).y(), 1e-6);
        assertEquals(10.0, shifted.get(1).x(), 1e-6);
        assertEquals(5.0, shifted.get(1).y(), 1e-6);
    }

    @Test
    void testCollectWayBundlesOrdersByRefAndGroupsSharedWays() {
        DataSet ds = new DataSet();
        Node n1 = new Node(new LatLon(50.0, 4.0));
        Node n2 = new Node(new LatLon(50.001, 4.0));
        Way shared = new Way();
        shared.addNode(n1);
        shared.addNode(n2);
        Way branch = new Way();
        branch.addNode(n1);
        branch.addNode(n2);
        ds.addPrimitive(n1);
        ds.addPrimitive(n2);
        ds.addPrimitive(shared);
        ds.addPrimitive(branch);

        Relation r10 = new Relation();
        r10.put("type", "route");
        r10.put("route", "bus");
        r10.put("ref", "10");
        r10.addMember(new RelationMember("", shared));

        Relation r2 = new Relation();
        r2.put("type", "route");
        r2.put("route", "bus");
        r2.put("ref", "2");
        r2.addMember(new RelationMember("", shared));
        r2.addMember(new RelationMember("", branch));

        ds.addPrimitive(r10);
        ds.addPrimitive(r2);

        Map<Way, List<Relation>> bundles = SpiderOffsetCalculator.collectWayBundles(List.of(r10, r2));
        assertEquals(List.of(r2, r10), bundles.get(shared));
        assertEquals(List.of(r2), bundles.get(branch));

        Relation seg = new Relation();
        seg.put("type", "route");
        seg.put("route", "bus");
        seg.addMember(new RelationMember("", branch));
        Relation composed = new Relation();
        composed.put("type", "route");
        composed.put("route", "bus");
        composed.put("ref", "5");
        composed.addMember(new RelationMember("", seg));
        ds.addPrimitive(seg);
        ds.addPrimitive(composed);

        Map<Way, List<Relation>> composedBundles = SpiderOffsetCalculator.collectWayBundles(List.of(r2, composed));
        assertEquals(List.of(r2, composed), composedBundles.get(branch));
    }

    @Test
    void testResolveRouteColorPrefersOsmColourTag() {
        Relation colored = new Relation();
        colored.put("colour", "#112233");
        assertEquals(new Color(0x11, 0x22, 0x33), SpiderOffsetCalculator.resolveRouteColor(colored, 0, 2));

        Relation uncolored = new Relation();
        uncolored.put("colour", "not-a-color");
        Color c0 = SpiderOffsetCalculator.resolveRouteColor(uncolored, 0, 3);
        Color c1 = SpiderOffsetCalculator.resolveRouteColor(uncolored, 1, 3);
        assertNotEquals(c0, c1);
        assertTrue(PTViewMode.fromKey("spider_bundles") == PTViewMode.SPIDER_BUNDLES);
        assertTrue(PTViewMode.fromKey("unknown") == PTViewMode.DEFAULT);
    }

    @Test
    void testCollectWayColorsDeduplicatesRepeatedColorsPerSegment() {
        DataSet ds = new DataSet();
        Node n1 = new Node(new LatLon(50.0, 4.0));
        Node n2 = new Node(new LatLon(50.001, 4.0));
        Node n3 = new Node(new LatLon(50.002, 4.0));
        Way shared = new Way();
        shared.addNode(n1);
        shared.addNode(n2);
        Way blueOnly = new Way();
        blueOnly.addNode(n2);
        blueOnly.addNode(n3);
        ds.addPrimitive(n1);
        ds.addPrimitive(n2);
        ds.addPrimitive(n3);
        ds.addPrimitive(shared);
        ds.addPrimitive(blueOnly);

        Relation r1 = new Relation();
        r1.put("type", "route");
        r1.put("route", "bus");
        r1.put("ref", "1");
        r1.put("colour", "red");
        r1.addMember(new RelationMember("", shared));

        Relation r1Return = new Relation();
        r1Return.put("type", "route");
        r1Return.put("route", "bus");
        r1Return.put("ref", "1B");
        r1Return.put("colour", "#E53935");
        r1Return.addMember(new RelationMember("", shared));

        Relation r2 = new Relation();
        r2.put("type", "route");
        r2.put("route", "bus");
        r2.put("ref", "2");
        r2.put("colour", "blue");
        r2.addMember(new RelationMember("", shared));
        r2.addMember(new RelationMember("", blueOnly));

        ds.addPrimitive(r1);
        ds.addPrimitive(r1Return);
        ds.addPrimitive(r2);

        Map<Way, List<Color>> wayColors = SpiderOffsetCalculator.collectWayColors(List.of(r1, r1Return, r2));
        Color red = SpiderOffsetCalculator.resolveRouteColor(r1, 0, 3);
        Color blue = SpiderOffsetCalculator.resolveRouteColor(r2, 2, 3);

        assertEquals(List.of(red, blue), wayColors.get(shared));
        assertEquals(List.of(blue), wayColors.get(blueOnly));
    }

    @Test
    void testSameRefWithoutColourAndRouteMasterColourDeduplicateOnSharedWay() {
        DataSet ds = new DataSet();
        Node n1 = new Node(new LatLon(50.0, 4.0));
        Node n2 = new Node(new LatLon(50.001, 4.0));
        Way shared = new Way();
        shared.setNodes(List.of(n1, n2));
        ds.addPrimitive(n1);
        ds.addPrimitive(n2);
        ds.addPrimitive(shared);

        Relation out11 = new Relation();
        out11.put("type", "route");
        out11.put("route", "bus");
        out11.put("ref", "11");
        out11.addMember(new RelationMember("", shared));

        Relation in11 = new Relation();
        in11.put("type", "route");
        in11.put("route", "bus");
        in11.put("ref", "11");
        in11.addMember(new RelationMember("", shared));

        Relation childGreen = new Relation();
        childGreen.put("type", "route");
        childGreen.put("route", "bus");
        childGreen.put("ref", "12");
        childGreen.addMember(new RelationMember("", shared));

        Relation masterGreen = new Relation();
        masterGreen.put("type", "route_master");
        masterGreen.put("colour", "green");
        masterGreen.addMember(new RelationMember("", childGreen));

        ds.addPrimitive(out11);
        ds.addPrimitive(in11);
        ds.addPrimitive(childGreen);
        ds.addPrimitive(masterGreen);

        Map<Way, List<Color>> wayColors = SpiderOffsetCalculator.collectWayColors(List.of(out11, in11, childGreen));
        // out11 and in11 share one fallback color, childGreen inherits green from masterGreen -> 2 distinct colors
        assertEquals(2, wayColors.get(shared).size());
    }

    @Test
    void testShouldShowWayForMinLengthThreshold() {
        assertEquals(2, PTProperties.SPIDER_MIN_WAY_LENGTH_METERS.getDefaultValue());

        // ~1.1m stub way (0.00001 deg lat)
        Way shortStub = new Way();
        shortStub.setNodes(List.of(
                new Node(new LatLon(50.0, 4.0)),
                new Node(new LatLon(50.00001, 4.0))));

        // ~111m street way (0.001 deg lat)
        Way street = new Way();
        street.setNodes(List.of(
                new Node(new LatLon(50.0, 4.0)),
                new Node(new LatLon(50.001, 4.0))));

        assertFalse(SpiderOffsetCalculator.shouldShowWayForMinLength(shortStub, 2.0));
        assertTrue(SpiderOffsetCalculator.shouldShowWayForMinLength(shortStub, 0.0));
        assertTrue(SpiderOffsetCalculator.shouldShowWayForMinLength(street, 2.0));
        assertFalse(SpiderOffsetCalculator.shouldShowWayForMinLength(street, 200.0));
    }

    private static void assertLine(List<SpiderOffsetCalculator.OffsetPoint> line, double... xy) {
        assertEquals(xy.length / 2, line.size(), line::toString);
        for (int i = 0; i < line.size(); i++) {
            assertEquals(xy[2 * i], line.get(i).x(), 1e-6, line::toString);
            assertEquals(xy[2 * i + 1], line.get(i).y(), 1e-6, line::toString);
        }
    }

    /** On the screen y goes down: to the right of a line that goes east is below it. */
    @Test
    void theLineBesideARoadKeepsItsDistance() {
        var a = new SpiderOffsetCalculator.OffsetPoint(0, 0);
        var b = new SpiderOffsetCalculator.OffsetPoint(100, 0);
        var c = new SpiderOffsetCalculator.OffsetPoint(100, 100);
        assertLine(SpiderOffsetCalculator.offsetStretches(List.of(a, b), List.of(7.0)), 0, 7, 100, 7);
        assertLine(SpiderOffsetCalculator.offsetStretches(List.of(b, a), List.of(7.0)), 100, -7, 0, -7);
        assertLine(SpiderOffsetCalculator.offsetStretches(List.of(a, b), List.of(-7.0)), 0, -7, 100, -7);
        // a corner
        assertLine(SpiderOffsetCalculator.offsetStretches(List.of(a, b, c), List.of(7.0, 7.0)), 0, 7, 93, 7, 93, 100);
        // a corner after which the line is in the next lane
        assertLine(SpiderOffsetCalculator.offsetStretches(List.of(a, b, c), List.of(7.0, 14.0)), 0, 7, 86, 7, 86, 100);
        // back over the same road: around its end, to the other side
        assertLine(SpiderOffsetCalculator.offsetStretches(List.of(a, b, a), List.of(7.0, 7.0)),
            0, 7, 100, 7, 100, -7, 0, -7);
        // to the next lane
        assertLine(SpiderOffsetCalculator.offsetStretches(List.of(a, b, new SpiderOffsetCalculator.OffsetPoint(200, 0)),
            List.of(7.0, 14.0)), 0, 7, 100, 7, 100, 14, 200, 14);
        assertTrue(SpiderOffsetCalculator.offsetStretches(List.of(a, new SpiderOffsetCalculator.OffsetPoint(1, 0)),
            List.of(7.0)).isEmpty(), "too short to see");
    }
}
