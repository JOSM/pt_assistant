// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.spi.preferences.Config;

/** A street from west to east with a node every 350 m; the platforms south of it are on the right going east. */
class StopOrderTest {

    private static final double SOUTH = 50.99995;
    private static final double NORTH = 51.00005;

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    private final DataSet ds = new DataSet();
    private long nextId = 1;
    private final List<Node> street = new ArrayList<>();
    private final List<Way> ways = new ArrayList<>();

    StopOrderTest() {
        for (int i = 0; i <= 5; i++) {
            street.add(node(i, 51.0));
        }
        for (int i = 0; i < 5; i++) {
            Way w = new Way(nextId++, 1);
            w.setNodes(List.of(street.get(i), street.get(i + 1)));
            w.put("highway", "primary");
            ds.addPrimitive(w);
            ways.add(w);
        }
    }

    private Node node(double x, double lat) {
        Node n = new Node(nextId++, 1);
        n.setCoor(new LatLon(lat, 4 + x * 0.005));
        ds.addPrimitive(n);
        return n;
    }

    private Node platform(double x, double lat, String name) {
        Node n = node(x, lat);
        n.put("highway", "bus_stop");
        n.put("public_transport", "platform");
        n.put("name", name);
        return n;
    }

    private Node position(int i, String name) {
        Node n = street.get(i);
        n.put("public_transport", "stop_position");
        n.put("bus", "yes");
        n.put("name", name);
        return n;
    }

    private Relation route(List<? extends OsmPrimitive> stops, List<Way> path) {
        Relation r = new Relation(nextId++, 1);
        r.put("type", "route");
        r.put("route", "bus");
        List<RelationMember> members = new ArrayList<>();
        stops.forEach(s -> members.add(new RelationMember(s.hasTag("public_transport", "platform") ? "platform" : "stop", s)));
        path.forEach(w -> members.add(new RelationMember("", w)));
        r.setMembers(members);
        ds.addPrimitive(r);
        return r;
    }

    private static List<OsmPrimitive> stops(List<RelationMember> members) {
        return members.stream().filter(m -> !m.isWay()).map(RelationMember::getMember).toList();
    }

    private List<Way> thereAndBack() {
        List<Way> path = new ArrayList<>(ways);
        for (int i = ways.size() - 1; i >= 0; i--) {
            path.add(ways.get(i));
        }
        return path;
    }

    @Test
    void stopsAlongTheRouteAreInOrder() {
        Relation r = route(List.of(platform(0.2, SOUTH, "A"), platform(1.5, SOUTH, "B"), platform(4.5, SOUTH, "C")), ways);
        assertEquals(StopOrder.State.IN_ORDER, StopOrder.of(r).state());
        assertEquals(r.getMembers(), StopOrder.of(r).sorted());
    }

    @Test
    void aStopThatIsListedTooLateIsFoundAndPutInItsPlace() {
        Node a = platform(0.2, SOUTH, "A");
        Node b = platform(1.5, SOUTH, "B");
        Node c = platform(2.5, SOUTH, "C");
        Node d = platform(4.5, SOUTH, "D");
        Relation r = route(List.of(a, c, d, b), ways);
        StopOrder order = StopOrder.of(r);
        assertEquals(StopOrder.State.MISPLACED, order.state());
        assertEquals(List.of(3), order.misplaced());
        assertEquals(List.of(a, b, c, d), stops(order.sorted()));
        r.setMembers(order.sorted());
        assertEquals(StopOrder.State.IN_ORDER, StopOrder.of(r).state());
    }

    @Test
    void stopPositionsApartFromTheirPlatformsAreBroughtTogether() {
        Node sa = position(1, "A");
        Node sb = position(3, "B");
        Node pa = platform(1, SOUTH, "A");
        Node pb = platform(3, SOUTH, "B");
        for (List<Node> listed : List.of(List.of(sa, sb, pa, pb), List.of(sa, pb, sb, pa))) {
            StopOrder order = StopOrder.of(route(listed, ways));
            assertEquals(StopOrder.State.PAIRS_APART, order.state(), listed.toString());
            assertEquals(List.of(sa, pa, sb, pb), stops(order.sorted()));
        }
        assertEquals(StopOrder.State.IN_ORDER, StopOrder.of(route(List.of(sa, pa, sb, pb), ways)).state());
        // the platform first is no error
        assertEquals(StopOrder.State.IN_ORDER, StopOrder.of(route(List.of(pa, sa, pb, sb), ways)).state());
    }

    @Test
    void outAndBackOverOneStreetTheSideOfThePlatformTellsWhenItIsServed() {
        Node a = platform(0.2, SOUTH, "A");
        Node b = platform(2.5, SOUTH, "B");
        Node c = platform(4.5, SOUTH, "C");
        Node b2 = platform(2.5, NORTH, "B");
        Node a2 = platform(0.2, NORTH, "A");
        assertEquals(StopOrder.State.IN_ORDER, StopOrder.of(route(List.of(a, b, c, b2, a2), thereAndBack())).state());
        StopOrder swapped = StopOrder.of(route(List.of(a, b2, c, b, a2), thereAndBack()));
        assertEquals(StopOrder.State.MISPLACED, swapped.state());
        assertEquals(List.of(a, b, c, b2, a2), stops(swapped.sorted()));
    }

    @Test
    void aStopThatIsServedTwiceCanBeListedTwice() {
        Node a = position(0, "A");
        Node b = position(3, "B");
        Node c = position(5, "C");
        assertEquals(StopOrder.State.IN_ORDER, StopOrder.of(route(List.of(a, b, c, b, a), thereAndBack())).state());
        StopOrder order = StopOrder.of(route(List.of(a, c, b, b, a), thereAndBack()));
        assertEquals(StopOrder.State.IN_ORDER, order.state(), "both calls at B on the way back: nothing speaks against it");
    }

    @Test
    void waysThatRunTheOtherWayAreToldFromStopsInTheWrongOrder() {
        Node a = platform(0.2, NORTH, "A");
        Node b = platform(2.5, NORTH, "B");
        Node c = platform(4.5, NORTH, "C");
        // the platforms are on the left of the ways: the stops are right, the ways are not
        Relation r = route(List.of(c, b, a), ways);
        assertEquals(StopOrder.State.WAYS_DIFFER, StopOrder.of(r).state());
        assertEquals(List.of(c, b, a), stops(StopOrder.of(r).sorted()));

        Node d = platform(0.2, SOUTH, "A");
        Node e = platform(2.5, SOUTH, "B");
        Node f = platform(4.5, SOUTH, "C");
        StopOrder order = StopOrder.of(route(List.of(f, e, d), ways));
        assertEquals(StopOrder.State.MISPLACED, order.state());
        assertEquals(List.of(d, e, f), stops(order.sorted()));
    }

    @Test
    void theStopsNamedInTheFromAndToTagsStayAtTheEnds() {
        Node a = platform(3, SOUTH, "A");
        Node b = platform(0.2, SOUTH, "B");
        Node c = platform(1.5, SOUTH, "C");
        Node d = platform(4.5, SOUTH, "D");
        Relation r = route(List.of(a, b, c, d), ways);
        assertEquals(StopOrder.State.MISPLACED, StopOrder.of(r).state());
        // the way of the first stop is missing: that the ways also pass it later on says nothing
        r.put("from", "A");
        assertEquals(StopOrder.State.IN_ORDER, StopOrder.of(r).state());

        Relation other = route(List.of(b, d, a, c), ways);
        other.put("to", "C");
        assertEquals(List.of(b, a, d, c), stops(StopOrder.of(other).sorted()));
    }

    @Test
    void aStopFarFromTheRouteSaysNothingAndStaysBehindTheOneBeforeIt() {
        Node a = platform(0.2, SOUTH, "A");
        Node far = platform(1, 51.01, "Far");
        Node b = platform(2.5, SOUTH, "B");
        assertEquals(StopOrder.State.IN_ORDER, StopOrder.of(route(List.of(a, far, b), ways)).state());
        Node c = platform(4.5, SOUTH, "C");
        assertEquals(List.of(a, b, c, far), stops(StopOrder.of(route(List.of(a, c, far, b), ways)).sorted()));
        assertEquals(StopOrder.State.IN_ORDER, StopOrder.of(route(List.of(b, a), List.of())).state());
    }
}
