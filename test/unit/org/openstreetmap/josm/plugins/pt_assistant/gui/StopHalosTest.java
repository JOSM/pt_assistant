// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.geom.Area;
import java.awt.geom.Point2D;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtStop;
import org.openstreetmap.josm.spi.preferences.Config;

class StopHalosTest {

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    private final DataSet ds = new DataSet();
    private long nextId = 1;

    private Node node(double lon, double lat) {
        Node n = new Node(nextId++, 1);
        n.setCoor(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    /** one pixel per 0.00001 degrees, y up */
    private static Point2D screen(Node n) {
        return new Point2D.Double(n.lon() * 100000, -n.lat() * 100000);
    }

    private Relation route(boolean inArea) {
        Node a = node(4.000, 51.0);
        Node pos = node(4.001, 51.0);
        Node c = node(4.002, 51.0);
        pos.put("public_transport", "stop_position");
        pos.put("bus", "yes");
        pos.put("name", "Kerk");
        Way road1 = way(a, pos);
        Way road2 = way(pos, c);
        // a platform way beside the road
        Node p1 = node(4.0008, 51.0002);
        Node p2 = node(4.0012, 51.0002);
        Way platform = way(p1, p2);
        platform.put("public_transport", "platform");
        platform.put("bus", "yes");
        platform.put("name", "Kerk");
        if (inArea) {
            Relation area = new Relation(nextId++, 1);
            area.put("type", "public_transport");
            area.put("public_transport", "stop_area");
            area.addMember(new RelationMember("platform", platform));
            area.addMember(new RelationMember("stop", pos));
            ds.addPrimitive(area);
        }
        Relation r = new Relation(nextId++, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("ref", "1");
        List<RelationMember> ms = new ArrayList<>();
        ms.add(new RelationMember("stop", pos));
        ms.add(new RelationMember("platform", platform));
        ms.add(new RelationMember("", road1));
        ms.add(new RelationMember("", road2));
        r.setMembers(ms);
        ds.addPrimitive(r);
        return r;
    }

    private Way way(Node... nodes) {
        Way w = new Way(nextId++, 1);
        w.setNodes(List.of(nodes));
        w.put("highway", "residential");
        ds.addPrimitive(w);
        return w;
    }

    private PtStop stopOf(Relation r) {
        return PtNetwork.build(ds.getRelations()).trip(r).visits().get(0).stop();
    }

    @Test
    void aPlatformAndStopPositionInOneStopAreaAreLinkedByTheArea() {
        assertEquals(StopHalos.Link.STOP_AREA, StopHalos.linkOf(stopOf(route(true))));
    }

    @Test
    void aPlatformAndStopPositionThatOnlyTheRouteListsTogetherAreLinkedByTheRoute() {
        assertEquals(StopHalos.Link.LISTED, StopHalos.linkOf(stopOf(route(false))));
    }

    @Test
    void aStopWithOnlyAStopPositionHasNoLink() {
        Node pos = node(4.0, 51.0);
        pos.put("public_transport", "stop_position");
        pos.put("bus", "yes");
        Way w = way(pos, node(4.001, 51.0));
        Relation r = new Relation(nextId++, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.setMembers(List.of(new RelationMember("stop", pos), new RelationMember("", w)));
        ds.addPrimitive(r);
        assertNull(StopHalos.linkOf(stopOf(r)));
    }

    @Test
    void theShadingFollowsThePlatformWayAndReachesTheStopPosition() {
        PtStop stop = stopOf(route(true));
        Area area = StopHalos.shape(stop.platform(), stop.stopPosition(), StopHalosTest::screen, 10);
        assertNotNull(area);
        Point2D position = screen(stop.stopPosition());
        Way platform = (Way) stop.platform();
        // the stop_position, both ends of the platform and the middle of it are in the shading
        assertTrue(area.contains(position));
        for (Node n : platform.getNodes()) {
            assertTrue(area.contains(screen(n)));
        }
        Point2D middle = new Point2D.Double((screen(platform.getNode(0)).getX() + screen(platform.getNode(1)).getX()) / 2,
            screen(platform.getNode(0)).getY());
        assertTrue(area.contains(middle));
        // and it is one piece that follows them, not a box around the whole route: far along the road it is not
        assertFalse(area.contains(new Point2D.Double(position.getX() + 100, position.getY())));
        // a band joins the two: halfway between the stop_position and the nearest point of the platform
        assertTrue(area.contains((position.getX() + middle.getX()) / 2, (position.getY() + middle.getY()) / 2));
    }

    @Test
    void theWaysTheRoutesUseAtTheStopAreShadedNearItButNotAlongTheirWholeLength() {
        PtStop stop = stopOf(route(true));
        assertEquals(2, stop.ways().size());
        Area without = StopHalos.shape(stop.platform(), stop.stopPosition(), StopHalosTest::screen, 10);
        Area with = StopHalos.shape(stop.platform(), stop.stopPosition(), stop.ways(), StopHalosTest::screen, 10);
        Point2D position = screen(stop.stopPosition());
        // 30 px along the road on either side: only with the ways; 200 px along it (the road is 100 px a side): none
        Point2D before = new Point2D.Double(position.getX() - 30, position.getY());
        Point2D after = new Point2D.Double(position.getX() + 30, position.getY());
        assertFalse(without.contains(before));
        assertTrue(with.contains(before));
        assertTrue(with.contains(after));
        assertFalse(with.contains(new Point2D.Double(position.getX() + 90, position.getY())));
    }

    @Test
    void aPlatformBesideTheWayGetsATriangleWithItsBaseAlongTheWay() {
        Way road = way(node(4.000, 51.0), node(4.002, 51.0));
        Node platform = node(4.001, 51.0002);
        Area a = StopHalos.wayTriangles(platform, List.of(road), StopHalosTest::screen, 14);
        assertNotNull(a);
        // between the platform (20 px above the road) and the road
        assertTrue(a.contains(400100, -5100010));
        // on the road, within the base, and beyond it
        assertTrue(a.contains(400110, -5100001));
        assertFalse(a.contains(400130, -5100001));
    }

    @Test
    void whereTwoWaysMeetEachGetsATriangleAlongItself() {
        Node a = node(4.000, 51.0);
        Node m = node(4.001, 51.0);
        Node c = node(4.002, 51.0);
        Way before = way(a, m);
        Way after = way(m, c);
        Node platform = node(4.001, 51.0002);
        Area one = StopHalos.wayTriangles(platform, List.of(before), StopHalosTest::screen, 14);
        assertTrue(one.contains(400093, -5100002));
        assertFalse(one.contains(400108, -5100002));
        Area both = StopHalos.wayTriangles(platform, List.of(before, after), StopHalosTest::screen, 14);
        assertTrue(both.contains(400093, -5100002));
        assertTrue(both.contains(400108, -5100002));
    }

    @Test
    void aPlatformOnTheWayGetsNoTriangle() {
        Way road = way(node(4.000, 51.0), node(4.002, 51.0));
        Node platform = node(4.001, 51.0);
        assertNull(StopHalos.wayTriangles(platform, List.of(road), StopHalosTest::screen, 14));
    }

    @Test
    void aStopWithOnlyAPlatformIsTiedToItsWays() {
        Way road1 = way(node(4.000, 51.0), node(4.001, 51.0));
        Way road2 = way(road1.lastNode(), node(4.002, 51.0));
        Node platform = node(4.0011, 51.0002);
        platform.put("public_transport", "platform");
        platform.put("bus", "yes");
        Relation r = new Relation(nextId++, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.setMembers(List.of(new RelationMember("platform", platform), new RelationMember("", road1),
            new RelationMember("", road2)));
        ds.addPrimitive(r);
        PtStop stop = stopOf(r);
        assertNull(stop.stopPosition());
        assertFalse(stop.ways().isEmpty());
        assertNotNull(StopHalos.wayTriangles(stop.platform(), stop.ways(), StopHalosTest::screen, 14));
    }
}
