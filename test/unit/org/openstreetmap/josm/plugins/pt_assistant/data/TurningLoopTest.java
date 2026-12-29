// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionTypeCalculator;

/** Tests splitting a road with a turning loop at its end. The loop is east of the road, drawn counterclockwise. */
class TurningLoopTest {

    private final DataSet ds = new DataSet();
    private final Node free = node(50, 4);
    private final Node join = node(50, 4.002);
    private final Node south = node(49.9998, 4.0023);
    private final Node east = node(50, 4.0026);
    private final Node north = node(50.0002, 4.0023);
    private final Way before = way(node(50.001, 4), free);
    private final Way after = way(free, node(49.999, 4));
    private final Way whole = way(free, join, south, east, north, join);

    private Node node(double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(Node... nodes) {
        Way w = new Way();
        w.setNodes(List.of(nodes));
        w.put("highway", "tertiary");
        ds.addPrimitive(w);
        return w;
    }

    private Relation route(Way... ways) {
        Relation r = new Relation();
        r.setKeys(Map.of("type", "route", "route", "bus"));
        Arrays.stream(ways).forEach(w -> r.addMember(new RelationMember("", w)));
        ds.addPrimitive(r);
        return r;
    }

    private Node platform(double lat, double lon) {
        Node n = node(lat, lon);
        n.setKeys(Map.of("highway", "bus_stop", "public_transport", "platform"));
        return n;
    }

    /** The nodes between which each way of a route goes, in the order in which it is driven. */
    private static String driven(Relation route, Map<Node, String> names) {
        List<String> out = new ArrayList<>();
        for (RelationMember m : route.getMembers()) {
            if (m.isWay()) {
                List<String> way = new ArrayList<>(m.getWay().getNodes().stream().map(n -> names.getOrDefault(n, "x")).toList());
                String text = String.join("", way);
                Collections.reverse(way);
                String reversed = String.join("", way);
                String last = out.isEmpty() ? "x" : out.get(out.size() - 1);
                out.add(text.charAt(0) == last.charAt(last.length() - 1) ? text : reversed);
            }
        }
        return String.join(" ", out);
    }

    private Map<Node, String> names() {
        return Map.of(free, "f", join, "j", south, "s", east, "e", north, "n");
    }

    @Test
    void aRoadWithALoopAtEitherEnd() {
        assertEquals(join, TurningLoop.of(whole).orElseThrow().join());
        assertEquals(east, TurningLoop.of(whole).orElseThrow().cut());
        Way reversed = way(join, north, east, south, join, free);
        assertEquals(join, TurningLoop.of(reversed).orElseThrow().join());
        assertTrue(TurningLoop.of(before).isEmpty());
        assertTrue(TurningLoop.of(way(join, south, east, north, join)).isEmpty(), "only a loop");
        assertTrue(TurningLoop.of(way(free, join, south, east, north, join, after.lastNode())).isEmpty(), "it goes on");
        whole.remove("highway");
        assertTrue(TurningLoop.of(whole).isEmpty());
    }

    @Test
    void isCutAtAForkElseAtAStop() {
        south.put("public_transport", "stop_position");
        assertEquals(south, TurningLoop.of(whole).orElseThrow().cut());
        way(north, node(50.001, 4.0023));
        assertEquals(north, TurningLoop.of(whole).orElseThrow().cut());
    }

    @Test
    void routesGoUpTheRoadAroundTheLoopAndBackOnce() {
        Relation twice = route(before, whole, whole, after);
        Relation once = route(before, whole, after);
        Relation ends = route(before, whole);
        Relation starts = route(whole, after);
        Relation gap = route(before, whole, way(node(50.1, 4), node(50.1, 4.1)));
        Relation foot = route(before, whole, whole, after);
        foot.put("route", "hiking");
        List<Relation> all = List.of(twice, once, ends, starts, gap);
        List<List<RelationMember>> old = all.stream().map(Relation::getMembers).toList();

        TurningLoop loop = TurningLoop.of(whole).orElseThrow();
        assertEquals(5, loop.routes().size());
        Command split = loop.split();
        assertTrue(split.executeCommand());
        // vehicles drive on the right, so they go around as the loop is drawn
        assertEquals("xf fj jse enj jf fx", driven(twice, names()));
        assertEquals("xf fj jse enj jf fx", driven(once, names()));
        assertEquals("xf fj jse enj", driven(ends, names()));
        assertTrue(starts.getMember(0).getWay().containsNode(south));
        assertTrue(starts.getMember(1).getWay().containsNode(north));
        assertTrue(driven(starts, names()).endsWith("jf fx"));
        assertEquals(4, starts.getMembersCount());
        assertEquals("xf fj jse enj", driven(gap, names()).substring(0, 13));

        split.undoCommand();
        assertEquals(old, all.stream().map(Relation::getMembers).toList());
        assertEquals(6, whole.getNodesCount());
    }

    @Test
    void aStopTellsWhichWayAround() {
        Relation inside = route(before, whole, whole, after);
        inside.addMember(0, new RelationMember("platform", platform(49.99992, 4.0023)));
        Relation outside = route(before, whole, whole, after);
        outside.addMember(0, new RelationMember("platform", platform(49.9997, 4.0023)));
        assertTrue(TurningLoop.of(whole).orElseThrow().split().executeCommand());
        assertEquals("xf fj jne esj jf fx", driven(inside, names()));
        assertEquals("xf fj jse enj jf fx", driven(outside, names()));
    }

    @Test
    void routesThatStartOrEndAtAStopOnTheLoopGetTheirHalfOfIt() {
        RelationMember stop = new RelationMember("platform", platform(49.9997, 4.0023));
        Relation ends = route(before, whole);
        ends.addMember(0, stop);
        Relation starts = route(whole, after);
        starts.addMember(0, stop);
        Relation passes = route(before, whole, whole, after);
        TurningLoop loop = TurningLoop.of(whole).orElseThrow();
        assertEquals(south, loop.cut(), "at the stop");
        assertTrue(loop.split().executeCommand());
        assertEquals("xf fj js", driven(ends, names()));
        assertEquals(4, starts.getMembersCount());
        assertTrue(starts.getMember(1).getWay().containsNode(north), "the half after the stop");
        assertEquals(6, passes.getMembersCount());
        for (Relation r : List.of(ends, starts, passes)) {
            List<RelationMember> ways = r.getMembers().stream().filter(RelationMember::isWay).toList();
            assertTrue(new WayConnectionTypeCalculator().updateLinks(null, ways).stream().skip(1).allMatch(link -> link.linkPrev));
        }
    }

    @Test
    void aRouteWithRolesIsLeftToJosm() {
        Relation roles = route(before);
        roles.addMember(new RelationMember("forward", whole));
        assertTrue(TurningLoop.of(whole).orElseThrow().split().executeCommand());
        assertEquals(List.of("", "forward", "forward", "forward"), roles.getMembers().stream().map(RelationMember::getRole).toList());
    }
}
