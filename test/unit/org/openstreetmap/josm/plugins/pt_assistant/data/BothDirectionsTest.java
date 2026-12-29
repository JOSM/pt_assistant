// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.actions.ConvertToV2Action;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;

/**
 * Tests a road from A in the west to D in the east, where vehicles drive on the right. Between B and C the road is two
 * one-way streets, the one to the east south of the other.
 */
@BasicPreferences
class BothDirectionsTest {

    private final DataSet ds = new DataSet();
    private final Relation route = new Relation();
    private final Node west = node(50, 4);
    private final Node fork = node(50, 4.01);
    private final Node join = node(50, 4.02);
    private final Node east = node(50, 4.03);
    private final Way first = way(west, fork);
    private final Way there = way(fork, node(49.999, 4.011), node(49.999, 4.019), join);
    private final Way back = way(join, node(50.001, 4.019), node(50.001, 4.011), fork);
    private final Way last = way(join, east);
    private final List<Node> south = new ArrayList<>();
    private final List<Node> north = new ArrayList<>();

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

    private Node stop(String name, double lat, double lon) {
        Node n = node(lat, lon);
        n.setKeys(Map.of("highway", "bus_stop", "name", name));
        return n;
    }

    @BeforeEach
    void makeRoute() {
        there.put("oneway", "yes");
        back.put("oneway", "yes");
        double[] lon = {4.001, 4.013, 4.017, 4.029};
        String[] names = {"A", "B", "C", "D"};
        for (int i = 0; i < 4; i++) {
            double aside = i == 1 || i == 2 ? 0.001 : 0;
            south.add(stop(names[i], 49.9999 - aside, lon[i]));
            north.add(stop(names[i], 50.0001 + aside, lon[i]));
        }
        route.setKeys(Map.of("type", "route", "route", "bus", "name", "Bus 5: A - D", "from", "A", "to", "D"));
        for (int i : new int[] {2, 0, 3, 1}) {
            route.addMember(new RelationMember("stop", north.get(i)));
            route.addMember(new RelationMember("stop", south.get(i)));
        }
        for (Way w : List.of(last, back, first, there)) {
            route.addMember(new RelationMember("", w));
        }
        ds.addPrimitive(route);
    }

    private static List<Object> stops(List<RelationMember> members) {
        return members.stream().filter(PTStop::isPTStop).map(m -> (Object) m.getMember()).toList();
    }

    private static List<Way> ways(List<RelationMember> members) {
        return members.stream().filter(RelationMember::isWay).map(RelationMember::getWay).toList();
    }

    private static List<Node> reversed(List<Node> nodes) {
        List<Node> out = new ArrayList<>(nodes);
        java.util.Collections.reverse(out);
        return out;
    }

    @Test
    void tellsTheDirectionsApartByTheSideOfTheRoad() {
        BothDirections both = BothDirections.of(route).orElseThrow();
        assertEquals(south, stops(both.members(1)));
        assertEquals(List.of(first, there, last), ways(both.members(1)));
        assertEquals(reversed(north), stops(both.members(-1)));
        assertEquals(List.of(last, back, first), ways(both.members(-1)));
        assertTrue(both.inBoth().isEmpty());
        assertTrue(both.members(1).stream().filter(PTStop::isPTStop).allMatch(m -> m.hasRole("platform")));
    }

    @Test
    void theTagsTellWhichEndIsTheStart() {
        route.put("from", "D");
        route.put("to", "Place (A)");
        assertEquals(reversed(north), stops(BothDirections.of(route).orElseThrow().members(1)));
    }

    @Test
    void aGapBetweenTheWaysDoesNotMatter() {
        route.removeMembersFor(first);
        way(west, node(50, 4.008));
        route.addMember(new RelationMember("", ds.getWays().stream().filter(w -> w.containsNode(west) && w != first)
            .findFirst().orElseThrow()));
        assertEquals(south, stops(BothDirections.of(route).orElseThrow().members(1)));
    }

    @Test
    void aStopInADeadEndStaysInBoth() {
        Way spur = way(fork, node(50.005, 4.01));
        Node hospital = stop("Hospital", 50.004, 4.0101);
        route.addMember(new RelationMember("", spur));
        route.addMember(new RelationMember("stop", hospital));
        BothDirections both = BothDirections.of(route).orElseThrow();
        assertEquals(List.of(hospital), both.inBoth());
        assertTrue(ways(both.members(1)).contains(spur));
        assertTrue(ways(both.members(-1)).contains(spur));
    }

    @Test
    void oneStopAtTheEndIsForBoth() {
        route.removeMembersFor(south.get(3));
        BothDirections both = BothDirections.of(route).orElseThrow();
        assertEquals(List.of(north.get(3)), both.inBoth());
    }

    @Test
    void aRouteForOneDirectionIsLeftAlone() {
        north.forEach(route::removeMembersFor);
        assertTrue(BothDirections.of(route).isEmpty());
    }

    @Test
    void aTripThereAndBackIsLeftAlone() {
        route.setMembers(List.of());
        south.forEach(p -> route.addMember(new RelationMember("platform", p)));
        reversed(north).forEach(p -> route.addMember(new RelationMember("platform", p)));
        for (Way w : List.of(first, there, last, last, back, first)) {
            route.addMember(new RelationMember("", w));
        }
        assertTrue(BothDirections.of(route).isEmpty());
        route.put("to", "A");
        assertTrue(BothDirections.of(route).isEmpty());
    }

    @Test
    void rolesThatTellTheDirectionComeFirst() {
        route.setMember(0, new RelationMember("backward_stop", route.getMember(0).getMember()));
        assertTrue(BothDirections.of(route).isEmpty());
    }

    @Test
    void theConversionSplitsTheRouteAndCanBeUndone() {
        List<RelationMember> before = route.getMembers();
        route.put("public_transport:version", "2");
        assertTrue(ConvertToV2Action.canConvert(route));
        PtV2Conversion conversion = new PtV2Conversion(route, r -> { });
        conversion.split(true, true, r -> { });
        var command = conversion.command();
        assertTrue(command.executeCommand());
        assertFalse(ConvertToV2Action.canConvert(route));
        assertEquals(south, stops(route.getMembers()));
        assertEquals(reversed(north), stops(conversion.getOpposite().getMembers()));
        assertEquals("Bus 5: D - A", conversion.getOpposite().get("name"));
        assertEquals("D", conversion.getOpposite().get("from"));
        assertEquals("platform", route.getMember(0).getRole());
        command.undoCommand();
        assertEquals(before, route.getMembers());
        assertEquals(1, ds.getRelations().size());
    }

    /** Adds a part of the route in the middle that has a stop on each side, but none of its ways. */
    private List<Node> stopsWithoutWays(boolean downloaded) {
        route.removeMembersFor(last);
        ds.removePrimitive(last);
        Node bend = node(50.01, 4.02);
        Node corner = node(50.01, 4.03);
        if (downloaded) {
            way(join, bend);
            way(corner, bend);
            way(corner, east);
        }
        // the last way of the route is east of the gap
        route.addMember(new RelationMember("", way(east, node(50, 4.05))));
        for (Node n : List.of(south.get(3), north.get(3))) {
            n.setCoor(new LatLon(n.lat(), 4.049));
        }
        List<Node> stops = List.of(stop("E", 50.005, 4.0202), stop("E", 50.005, 4.0198), stop("F", 50.0099, 4.025),
            stop("F", 50.0101, 4.025));
        stops.forEach(n -> route.addMember(new RelationMember("stop", n)));
        return stops;
    }

    @Test
    void roadsThatAreMissingInTheRouteTellTheDirectionToo() {
        List<Node> more = stopsWithoutWays(true);
        BothDirections found = BothDirections.of(route).orElseThrow();
        assertEquals(4, found.inBoth().size());
        BothDirections both = found.withMissingRoads();
        assertEquals(List.of(), both.inBoth());
        assertEquals(List.of(south.get(0), south.get(1), south.get(2), more.get(0), more.get(2), south.get(3)),
            stops(both.members(1)));
        assertEquals(List.of(north.get(3), more.get(3), more.get(1), north.get(2), north.get(1), north.get(0)),
            stops(both.members(-1)));
        assertEquals(3, ways(both.members(1)).size());
    }

    @Test
    void stopsStayInBothIfTheirRoadIsNotDownloaded() {
        List<Node> more = stopsWithoutWays(false);
        BothDirections both = BothDirections.of(route).orElseThrow().withMissingRoads();
        assertEquals(more.size(), both.inBoth().size());
    }

    @Test
    void aNameWithoutBothEndsStaysAsItIs() {
        assertEquals("Bus 5", PtV2Conversion.swapped("Bus 5", "A", "D"));
        assertEquals("A - D - A", PtV2Conversion.swapped("A - D - A", "A", "D"));
        assertEquals("Bus 5: D - C - B - A", PtV2Conversion.swapped("Bus 5: A - B - C - D", "A", "D"));
        assertEquals("Bus 5: D => A", PtV2Conversion.swapped("Bus 5: A => D", "A (Station)", "D (School)"));
        route.remove("to");
        assertTrue(PtV2Conversion.flipped(route).isEmpty());
    }

    @Test
    void fromAndToOnlyChangePlacesWhereThatIsWanted() {
        route.put("note", "A - D, only on schooldays");
        route.put("via", "B;C");
        PtV2Conversion conversion = new PtV2Conversion(route, r -> { });
        conversion.flip(true, true);
        conversion.split(true, false, r -> { });
        assertTrue(conversion.command().executeCommand());
        assertEquals("D", route.get("from"));
        assertEquals("Bus 5: D - A", route.get("name"));
        assertEquals("D - A, only on schooldays", route.get("note"));
        assertEquals("C;B", route.get("via"));
        assertEquals(south, stops(route.getMembers()));
        assertEquals("A", conversion.getOpposite().get("from"));
        assertEquals("Bus 5: A - D", conversion.getOpposite().get("name"));
    }

    @Test
    void theNewRouteCanKeepTheTags() {
        PtV2Conversion conversion = new PtV2Conversion(route, r -> { });
        conversion.flip(false, false);
        conversion.split(true, false, r -> { });
        assertEquals("A", conversion.getOpposite().get("from"));
        assertEquals("Bus 5: A - D", conversion.getOpposite().get("name"));
    }
}
