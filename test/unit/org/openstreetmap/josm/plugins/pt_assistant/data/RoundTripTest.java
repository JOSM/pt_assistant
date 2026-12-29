// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;

/** Tests a route that goes east from Town over one road, around a block near Church, and back. */
class RoundTripTest {

    private final DataSet ds = new DataSet();
    private final Node a = node(50, 4);
    private final Node b = node(50, 4.01);
    private final Node c = node(50, 4.02);
    private final Way first = way(a, b);
    private final Way second = way(b, c);
    private final Way south = way(c, node(49.998, 4.02), node(49.998, 4.03));
    private final Way north = way(south.lastNode(), node(50, 4.03), c);
    private final Relation route = new Relation();

    private Node node(double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(Node... nodes) {
        Way w = new Way();
        w.setNodes(List.of(nodes));
        w.put("highway", "secondary");
        ds.addPrimitive(w);
        return w;
    }

    private RelationMember stop(String name, double lat, double lon) {
        Node n = node(lat, lon);
        n.setKeys(Map.of("highway", "bus_stop", "public_transport", "platform", "name", name));
        return new RelationMember("stop", n);
    }

    @BeforeEach
    void makeRoute() {
        route.setKeys(Map.of("type", "route", "route", "bus", "ref", "5", "from", "Town", "to", "Town", "via", "Church",
            "name", "Bus 5: Town - Church - Town", "public_transport:version", "1+2"));
        List<RelationMember> members = new ArrayList<>(List.of(stop("Town", 49.9999, 4.001), stop("Mill", 49.9999, 4.015),
            stop("Church Street", 49.9979, 4.025), stop("Farm", 49.9995, 4.0302), stop("Mill", 50.0001, 4.014),
            stop("Town", 50.0001, 4.0012)));
        for (Way w : List.of(first, second, south, north, second, first)) {
            members.add(new RelationMember("", w));
        }
        route.setMembers(members);
        ds.addPrimitive(route);
    }

    private static List<String> names(Relation r) {
        return r.getMembers().stream().filter(RelationMember::isNode).map(m -> m.getNode().getName()).toList();
    }

    private static List<Way> ways(Relation r) {
        return r.getMembers().stream().filter(RelationMember::isWay).map(RelationMember::getWay).toList();
    }

    @Test
    void isRecognised() {
        RoundTrip trip = RoundTrip.of(route).orElseThrow();
        assertEquals(6, trip.stops().size());
        assertEquals(List.of(1, 2, 3, 4), trip.turns());
        assertEquals(2, trip.suggestedTurn(), "the name of the route has Church in the middle");
        assertTrue(BothDirections.of(route).isEmpty());
    }

    @Test
    void theFarthestStopIfNoTagTellsWhereItTurns() {
        route.remove("via");
        route.put("name", "Bus 5");
        assertEquals(3, RoundTrip.of(route).orElseThrow().suggestedTurn());
    }

    @Test
    void otherRoutesAreNot() {
        List<RelationMember> members = route.getMembers();
        route.removeMember(route.getMembersCount() - 2);
        assertTrue(RoundTrip.of(route).isEmpty(), "a gap");

        List<RelationMember> mixed = new ArrayList<>(members);
        Collections.swap(mixed, 1, 3);
        route.setMembers(mixed);
        assertTrue(RoundTrip.of(route).isEmpty(), "the stops are not in order");

        route.setMembers(members.stream().filter(m -> m != members.get(5)).toList());
        route.put("to", "Mill");
        assertTrue(RoundTrip.of(route).isEmpty(), "it ends elsewhere");
    }

    @Test
    void canStayOneRoute() {
        List<RelationMember> before = route.getMembers();
        PtV2Conversion conversion = new PtV2Conversion(route, r -> { });
        conversion.keep(RoundTrip.of(route).orElseThrow(), r -> { });
        assertTrue(conversion.command().executeCommand());
        assertEquals("2", route.get("public_transport:version"));
        assertEquals("Bus 5: Town - Church - Town", route.get("name"));
        assertEquals(before.stream().map(RelationMember::getMember).toList(),
            route.getMembers().stream().map(RelationMember::getMember).toList());
        assertTrue(route.getMembers().stream().filter(RelationMember::isNode).allMatch(m -> m.hasRole("platform")));
        assertEquals(1, ds.getRelations().size());
    }

    @Test
    void isSplitWhereItTurns() {
        List<RelationMember> before = route.getMembers();
        PtV2Conversion conversion = new PtV2Conversion(route, r -> { });
        conversion.split(RoundTrip.of(route).orElseThrow(), 2, true, r -> { });
        Command command = conversion.command();
        assertTrue(command.executeCommand());
        Relation back = conversion.getOpposite();
        assertEquals(List.of("Town", "Mill", "Church Street"), names(route));
        assertEquals(List.of("Church Street", "Farm", "Mill", "Town"), names(back));
        assertEquals(List.of(first, second, south), ways(route));
        assertEquals(List.of(south, north, second, first), ways(back), "the way of the stop is in both");
        assertEquals("Bus 5: Town - Church", route.get("name"));
        assertEquals("Bus 5: Church - Town", back.get("name"));
        assertEquals(List.of("Town", "Church"), List.of(route.get("from"), route.get("to")));
        assertEquals(List.of("Church", "Town"), List.of(back.get("from"), back.get("to")));
        assertFalse(route.hasKey("via"));
        assertEquals(List.of(route, back), PtV2Conversion.routeMasterOf(route).getMemberPrimitivesList());
        command.undoCommand();
        assertEquals(before, route.getMembers());
        assertEquals(1, ds.getRelations().size());
    }

    @Test
    void eachRouteHasItsOwnWayWhereTwoMeetAtTheStop() {
        List<RelationMember> members = route.getMembers();
        Node position = south.lastNode();
        position.setKeys(Map.of("public_transport", "stop_position", "highway", "stop", "name", "Corner"));
        members.set(2, new RelationMember("stop", position));
        route.setMembers(members);
        RoundTrip trip = RoundTrip.of(route).orElseThrow();
        assertEquals(List.of(first, second, south),
            trip.members(2, true).stream().filter(RelationMember::isWay).map(RelationMember::getWay).toList());
        assertEquals(List.of(north, second, first),
            trip.members(2, false).stream().filter(RelationMember::isWay).map(RelationMember::getWay).toList());
        assertEquals("Bus 5: Town - Corner", trip.tags(2, true).get("name"));
        assertEquals("Bus 5: Corner - Town", trip.tags(2, false).get("name"));
    }
}
