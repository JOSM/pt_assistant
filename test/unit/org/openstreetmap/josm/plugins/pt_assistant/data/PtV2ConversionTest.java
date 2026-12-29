// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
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
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/** Tests the conversion of a route with the stops of both directions. */
class PtV2ConversionTest {

    private final DataSet ds = new DataSet();
    private final Relation route = new Relation();
    private final Node a1 = stop("A", 50, 4);
    private final Node b1 = stop("B", 50, 4.01);
    private final Node a2 = stop("A", 50.0002, 4);
    private final Node b2 = stop("B", 50.0002, 4.01);
    private final Way first = way(new Node(new LatLon(50.0001, 3.999)), new Node(new LatLon(50.0001, 4.005)));
    private final Way second = way(first.lastNode(), new Node(new LatLon(50.0001, 4.011)));

    private Node stop(String name, double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        n.setKeys(Map.of("public_transport", "platform", "highway", "bus_stop", "name", name));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(Node... nodes) {
        Way w = new Way();
        w.setNodes(List.of(nodes));
        w.put("highway", "residential");
        ds.addPrimitiveRecursive(w);
        return w;
    }

    private static RelationMember m(String role, org.openstreetmap.josm.data.osm.OsmPrimitive p) {
        return new RelationMember(role, p);
    }

    @BeforeEach
    void makeRoute() {
        route.setKeys(Map.of("type", "route", "route", "bus", "ref", "5", "from", "A", "to", "B"));
        route.setMembers(List.of(m("backward_platform", b2), m("forward_platform", a1), m("forward:platform:2", b1),
            m("backward_platform", a2), m("", first), m("", second)));
        ds.addPrimitive(route);
    }

    private static Command convert(Relation route, boolean opposite, boolean master) {
        PtV2Conversion conversion = new PtV2Conversion(route, r -> { });
        conversion.split(opposite, master, r -> { });
        return conversion.command();
    }

    private Relation masterWithOtherRoute(Map<String, String> tags, Node stop) {
        Relation other = new Relation();
        other.setKeys(Map.of("type", "route", "route", "bus", "ref", "5"));
        other.addMember(m("platform", stop));
        ds.addPrimitive(other);
        Relation master = new Relation();
        master.setKeys(tags);
        master.addMember(m("", other));
        ds.addPrimitive(master);
        return master;
    }

    @Test
    void bothRoutesGoInTheRouteMasterThatTheLineHas() {
        Relation master = masterWithOtherRoute(Map.of("type", "route_master", "route_master", "bus", "ref", "5"), a1);
        assertEquals(master, PtV2Conversion.routeMasterOfLine(route));
        Command command = convert(route, true, true);
        assertTrue(command.executeCommand());
        assertEquals(3, master.getMembersCount());
        assertEquals(route, master.getMember(1).getRelation());
        assertEquals(master, PtV2Conversion.routeMasterOf(route));
        command.undoCommand();
        assertEquals(1, master.getMembersCount());
    }

    @Test
    void aRouteMasterOfAnotherLineIsNotUsed() {
        route.put("network", "SL");
        masterWithOtherRoute(Map.of("type", "route_master", "route_master", "bus", "ref", "6"), a1);
        masterWithOtherRoute(Map.of("type", "route_master", "route_master", "tram", "ref", "5"), a1);
        masterWithOtherRoute(Map.of("type", "route_master", "route_master", "bus", "ref", "5", "network", "UL"), a1);
        masterWithOtherRoute(Map.of("type", "route_master", "route_master", "bus", "ref", "5"), stop("Elsewhere", 51, 5));
        assertNull(PtV2Conversion.routeMasterOfLine(route));
    }

    @Test
    void splitsTheDirectionsAndUndoesItInOneStep() {
        List<RelationMember> before = route.getMembers();
        Command command = convert(route, true, true);
        assertEquals(before, route.getMembers());
        assertTrue(command.executeCommand());

        assertTrue(RouteUtils.isVersionTwoPTRoute(route));
        assertEquals(List.of(m("platform", a1), m("platform", b1), m("", first), m("", second)), route.getMembers());
        Relation master = PtV2Conversion.routeMasterOf(route);
        assertEquals(Map.of("type", "route_master", "route_master", "bus", "ref", "5"), master.getKeys());
        assertEquals(route, master.getMember(0).getRelation());
        Relation opposite = master.getMember(1).getRelation();
        assertTrue(RouteUtils.isVersionTwoPTRoute(opposite));
        assertEquals("B", opposite.get("from"));
        assertEquals("A", opposite.get("to"));
        assertEquals(List.of(m("platform", a2), m("platform", b2), m("", second), m("", first)), opposite.getMembers());

        command.undoCommand();
        assertEquals(1, ds.getRelations().size());
        assertEquals(before, route.getMembers());
        assertFalse(route.hasKey("public_transport:version"));
    }

    @Test
    void addsTheNewRouteToTheRouteMasterThatIsThere() {
        Relation master = new Relation();
        master.setKeys(Map.of("type", "route_master", "route_master", "bus", "name", "Five"));
        master.addMember(m("", route));
        ds.addPrimitive(master);
        assertTrue(convert(route, true, true).executeCommand());
        assertEquals(3, ds.getRelations().size());
        assertEquals(2, master.getMembersCount());
        assertEquals("Five", master.get("name"));
    }

    @Test
    void onlyConvertsTheRouteIfNothingElseIsWanted() {
        assertTrue(convert(route, false, true).executeCommand());
        assertEquals(1, ds.getRelations().size());
        assertEquals(4, route.getMembersCount());
        assertNull(PtV2Conversion.routeMasterOf(route));
    }

    @Test
    void keepsWhatIsServedTwiceAndTheEndRoles() {
        Node a3 = new Node(new LatLon(50.0001, 4.0));
        a3.setKeys(Map.of("public_transport", "stop_position", "bus", "yes", "name", "A"));
        ds.addPrimitive(a3);
        List<RelationMember> members = new ArrayList<>(List.of(m("stop_entry_only", a3), m("platform_entry_only", a1),
            m("platform", b1), m("platform", a1), m("", first), m("", second), m("", first)));
        assertEquals(members, PtV2Conversion.direction(members, "backward"));
        assertEquals(List.of(m("platform", a1), m("platform", b1), m("stop_entry_only", a3), m("platform_entry_only", a1),
            m("", first), m("", second), m("", first)), PtV2Conversion.reversed(members));
    }

    @Test
    void addsTheWayNextToThePlatformsOnce() {
        Relation v2 = new Relation(route);
        v2.clearOsmMetadata();
        v2.setMembers(List.of(m("platform", a1), m("platform", a2), m("platform", b1)));
        ds.addPrimitive(v2);
        RouteUtils.addWayMembersAdjacentToPlatforms(v2);
        List<Way> ways = v2.getMembers().stream().filter(RelationMember::isWay).map(RelationMember::getWay).toList();
        assertFalse(ways.isEmpty());
        assertEquals(ways.stream().distinct().toList(), ways);
    }
}
