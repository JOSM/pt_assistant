// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.WaySegment;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

@BasicPreferences
@Projection
class AddStopPositionActionTest {

    @Test
    void findSplittableParentWayPrefersUnsplitPTRouteWay() {
        DataSet ds = new DataSet();
        Node a = new Node(new LatLon(50.0, 4.0));
        Node stopPos = new Node(new LatLon(50.001, 4.0));
        Node b = new Node(new LatLon(50.002, 4.0));
        Node side = new Node(new LatLon(50.001, 4.001));
        ds.addPrimitive(a);
        ds.addPrimitive(stopPos);
        ds.addPrimitive(b);
        ds.addPrimitive(side);

        // Already split at stopPos (stopPos is endpoint)
        Way sideWay = new Way();
        sideWay.setNodes(List.of(stopPos, side));
        sideWay.put("highway", "residential");

        // Unsplit PT route way containing stopPos as an interior node
        Way ptWay = new Way();
        ptWay.setNodes(List.of(a, stopPos, b));
        ptWay.put("highway", "residential");

        ds.addPrimitive(sideWay);
        ds.addPrimitive(ptWay);

        Relation bus = new Relation();
        bus.put("type", "route");
        bus.put("route", "bus");
        bus.addMember(new RelationMember("", ptWay));
        ds.addPrimitive(bus);

        assertEquals(ptWay, AddStopPositionAction.findSplittableParentWay(stopPos));
    }

    @Test
    void removeStubFromRouteRemovesDisconnectedOuterStubEvenWhenReversed() {
        DataSet ds = new DataSet();
        Node outerStubEnd = new Node(new LatLon(50.0, 4.0));
        Node stopPos = new Node(new LatLon(50.001, 4.0));
        Node junction = new Node(new LatLon(50.002, 4.0));
        Node nextEnd = new Node(new LatLon(50.003, 4.0));
        ds.addPrimitive(outerStubEnd);
        ds.addPrimitive(stopPos);
        ds.addPrimitive(junction);
        ds.addPrimitive(nextEnd);

        Way innerConnected = new Way();
        innerConnected.setNodes(List.of(stopPos, junction));
        Way outerStub = new Way();
        outerStub.setNodes(List.of(outerStubEnd, stopPos));
        Way nextWay = new Way();
        nextWay.setNodes(List.of(junction, nextEnd));
        ds.addPrimitive(innerConnected);
        ds.addPrimitive(outerStub);
        ds.addPrimitive(nextWay);

        // Simulate reversed split order where innerConnected is at index 0 and outerStub at index 1
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.addMember(new RelationMember("", innerConnected));
        route.addMember(new RelationMember("", outerStub));
        route.addMember(new RelationMember("", nextWay));
        ds.addPrimitive(route);

        route.setMembers(new StopSplit(innerConnected, outerStub, stopPos).withoutStubs(route.getMembers()));

        assertEquals(2, route.getMembersCount());
        assertTrue(route.getMemberPrimitivesList().contains(innerConnected));
        assertTrue(route.getMemberPrimitivesList().contains(nextWay));
        assertFalse(route.getMemberPrimitivesList().contains(outerStub));
    }

    /** A bus route that starts on a way, A-B-C, and goes on along a longer way that passes through C. */
    private static final class Fixture {
        final DataSet ds = new DataSet();
        final Node a = node(50.000, 4.0);
        final Node b = node(50.002, 4.0);
        final Node c = node(50.004, 4.0);
        final Node beforeC = node(50.004, 3.998);
        final Node afterC = node(50.004, 4.002);
        final Way first = way(a, b, c);
        final Way next = way(beforeC, c, afterC);
        final Relation route = new Relation();

        Fixture() {
            route.put("type", "route");
            route.put("route", "bus");
            route.addMember(new RelationMember("", first));
            route.addMember(new RelationMember("", next));
            ds.addPrimitive(route);
        }

        private Node node(double lat, double lon) {
            Node n = new Node(new LatLon(lat, lon));
            ds.addPrimitive(n);
            return n;
        }

        private Way way(Node... nodes) {
            Way w = new Way();
            w.setNodes(List.of(nodes));
            w.put("highway", "residential");
            ds.addPrimitive(w);
            return w;
        }

        List<Way> routeWays() {
            return route.getMembers().stream().filter(RelationMember::isWay).map(RelationMember::getWay).toList();
        }
    }

    @Test
    void theRouteKeepsThePieceThatReachesItsNextWayEvenWhenThatWayIsNotSplitThere() {
        Fixture f = new Fixture();
        // a click between B and C, a little to the side of the way
        EastNorth click = new LatLon(50.003, 4.0001).getEastNorth(ProjectionRegistry.getProjection());
        AddStopPositionAction.StopPositionEdit edit = AddStopPositionAction.addStopPosition(f.ds, null, click,
            List.of(new WaySegment(f.first, 1)), true, false, List.of());
        assertEquals(List.of(f.first, f.next), f.routeWays(), "nothing changes before the command is executed");
        edit.command().executeCommand();

        Node stop = edit.stopPosition();
        assertEquals("stop_position", stop.get("public_transport"));
        assertEquals("yes", stop.get("bus"));
        List<Way> ways = f.routeWays();
        assertEquals(2, ways.size(), "route ways " + ways);
        Way kept = ways.get(0);
        assertTrue(kept.isFirstLastNode(stop) && kept.isFirstLastNode(f.c), "kept " + kept.getNodes());
        assertEquals(f.next, ways.get(1));
    }

    @Test
    void oneUndoTakesTheWholeStopPositionBack() {
        Fixture f = new Fixture();
        EastNorth click = new LatLon(50.003, 4.0001).getEastNorth(ProjectionRegistry.getProjection());
        AddStopPositionAction.StopPositionEdit edit = AddStopPositionAction.addStopPosition(f.ds, null, click,
            List.of(new WaySegment(f.first, 1)), true, false, List.of());
        edit.command().executeCommand();
        int nodesBefore = 5;
        assertEquals(nodesBefore + 1, f.ds.getNodes().stream().filter(n -> !n.isDeleted()).count());

        edit.command().undoCommand();

        assertEquals(List.of(f.a, f.b, f.c), f.first.getNodes());
        assertEquals(List.of(f.first, f.next), f.routeWays());
        assertEquals(nodesBefore, f.ds.getNodes().stream().filter(n -> !n.isDeleted()).count());
        assertEquals(2, f.ds.getWays().stream().filter(w -> !w.isDeleted()).count());

        edit.command().executeCommand();
        assertEquals(2, f.routeWays().size(), "redo splits again");
        assertTrue(f.routeWays().get(0).isFirstLastNode(f.c));
    }
}
