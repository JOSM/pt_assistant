// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.spi.preferences.Config;

/** The route editor's strip model and its PTv2 member writing. */
class RouteEditorTest {

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    private final DataSet ds = new DataSet();
    private long nextId = 1;

    private Node node(double lon) {
        Node n = new Node(nextId++, 1);
        n.setCoor(new LatLon(51.0, 4.0 + lon));
        ds.addPrimitive(n);
        return n;
    }

    private Node stopPosition(Node n, String name) {
        n.put("public_transport", "stop_position");
        n.put("bus", "yes");
        n.put("name", name);
        return n;
    }

    private Node platform(double lon, String name) {
        Node p = new Node(nextId++, 1);
        p.setCoor(new LatLon(51.0001, 4.0 + lon));
        p.put("highway", "bus_stop");
        p.put("public_transport", "platform");
        p.put("name", name);
        ds.addPrimitive(p);
        return p;
    }

    private Way way(Node... nodes) {
        Way w = new Way(nextId++, 1);
        w.setNodes(List.of(nodes));
        w.put("highway", "primary");
        ds.addPrimitive(w);
        return w;
    }

    private Relation route(List<OsmPrimitive> stops, Way... ways) {
        Relation r = new Relation(nextId++, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("ref", "1");
        List<RelationMember> members = new ArrayList<>();
        for (OsmPrimitive s : stops) {
            boolean position = "stop_position".equals(s.get("public_transport"));
            members.add(new RelationMember(position ? "stop" : "platform", s));
        }
        for (Way w : ways) {
            members.add(new RelationMember("", w));
        }
        r.setMembers(members);
        ds.addPrimitive(r);
        return r;
    }

    // A -w01- . -w12- B (joint) -w23- . -w34(with C inside)- end
    private Node n0;
    private Node b;
    private Node c;
    private Node pa;
    private Node pb;
    private Node pc;
    private Way w01;
    private Way w12;
    private Way w23;
    private Way w34;
    private Relation r;

    private void fixture() {
        n0 = stopPosition(node(0), "A");
        Node n1 = node(0.001);
        b = stopPosition(node(0.002), "B");
        Node n3 = node(0.003);
        c = stopPosition(node(0.0035), "C");
        Node n4 = node(0.004);
        pa = platform(0, "A");
        pb = platform(0.002, "B");
        pc = platform(0.0035, "C");
        w01 = way(n0, n1);
        w12 = way(n1, b);
        w23 = way(b, n3);
        w34 = way(n3, c, n4);
        r = route(List.of(n0, pa, b, pb, c, pc), w01, w12, w23, w34);
    }

    private RouteStrip strip(boolean leftHand) {
        return new RouteStrip(PtNetwork.build(ds.getRelations()).trip(r), leftHand);
    }

    @Test
    void rowsRunWithTheTripAndStopsSitAtTheirWays() {
        fixture();
        RouteStrip strip = strip(false);
        assertTrue(strip.editable());
        assertFalse(strip.leftHand());
        assertEquals(List.of(w01, w12, w23, w34), strip.rows().stream().map(row -> row.way().way().way()).toList());
        assertEquals(3, strip.marks().size());
        RouteStrip.StopMark a = strip.marks().get(0);
        assertEquals(0, a.row());
        assertEquals(0.0, a.fraction());
        RouteStrip.StopMark atB = strip.marks().get(1);
        // B is where w12 ends and w23 begins: drawn at the top of w12, at the joint
        assertEquals(1, atB.row());
        assertEquals(1.0, atB.fraction());
        assertTrue(atB.atJoint());
        RouteStrip.StopMark atC = strip.marks().get(2);
        assertEquals(3, atC.row());
        assertEquals(0.5, atC.fraction());
        assertFalse(atC.atJoint());
        assertEquals(3.5, strip.position(atC.visit()));
        assertEquals(1, strip.rowOf(w12));
        assertNotNull(strip.markOf(pb));
        assertTrue(strip.unplaced().isEmpty());
        assertTrue(strip(true).leftHand());
    }

    @Test
    void stopsFarFromTheWaysAreListedApart() {
        fixture();
        Node far = platform(0.5, "Far away");
        List<RelationMember> members = new ArrayList<>(r.getMembers());
        members.add(6, new RelationMember("platform", far));
        r.setMembers(members);
        RouteStrip strip = strip(false);
        assertEquals(1, strip.unplaced().size());
        assertEquals(far, strip.unplaced().get(0).stop().platform());
    }

    private RouteMemberWriter.Stops stops() {
        PtNetwork net = PtNetwork.build(ds.getRelations());
        return RouteMemberWriter.stops(r.getMembers(), net::stop);
    }

    private static List<OsmPrimitive> primitives(List<RelationMember> members) {
        return members.stream().map(RelationMember::getMember).map(p -> (OsmPrimitive) p).toList();
    }

    @Test
    void stopPositionAndPlatformFormOneGroup() {
        fixture();
        RouteMemberWriter.Stops stops = stops();
        assertEquals(List.of(List.of(0, 1), List.of(2, 3), List.of(4, 5)), stops.groups());
        assertEquals(1, stops.groupOf(3));
        assertEquals(-1, stops.groupOf(6));
    }

    @Test
    void movingAStopKeepsPtv2Order() {
        fixture();
        List<RelationMember> moved = RouteMemberWriter.moveStop(stops(), 2, -1);
        assertEquals(List.of(n0, pa, c, pc, b, pb, w01, w12, w23, w34), primitives(moved));
        assertEquals(List.of("stop", "platform", "stop", "platform", "stop", "platform", "", "", "", ""),
            moved.stream().map(RelationMember::getRole).toList());
    }

    @Test
    void sortingFollowsThePathAndKeepsUnknownStopsWithTheirNeighbour() {
        fixture();
        r.setMembers(RouteMemberWriter.moveStop(stops(), 2, -1));
        RouteMemberWriter.Stops stops = stops();
        // positions in the new member order: A, C, B; plus nothing unknown
        List<RelationMember> sorted = RouteMemberWriter.sortAlongPath(stops, List.of(0.0, 3.5, 2.0));
        assertEquals(List.of(n0, pa, b, pb, c, pc, w01, w12, w23, w34), primitives(sorted));
        List<RelationMember> withUnknown = RouteMemberWriter.sortAlongPath(stops, List.of(0.0, Double.NaN, 2.0));
        // C has no position: it stays right after A
        assertEquals(List.of(n0, pa, c, pc, b, pb), primitives(withUnknown).subList(0, 6));
    }

    @Test
    void insertedStopsGoToTheirPlaceAndWaysAfterTheSelectedOne() {
        fixture();
        Node pd = platform(0.003, "D");
        RouteMemberWriter.Stops stops = stops();
        List<RelationMember> inserted = RouteMemberWriter.insertStops(stops, List.of(0.0, 2.0, 3.5),
            List.of(List.of(new RelationMember("platform", pd))), List.of(3.0));
        assertEquals(List.of(n0, pa, b, pb, pd, c, pc, w01, w12, w23, w34), primitives(inserted));

        Way extra = way(node(0.01), node(0.02));
        List<RelationMember> withWay = RouteMemberWriter.insertWays(r.getMembers(), 7, List.of(extra));
        assertEquals(List.of(w01, w12, extra, w23, w34), primitives(withWay).subList(6, 11));
        List<RelationMember> appended = RouteMemberWriter.insertWays(r.getMembers(), -1, List.of(extra));
        assertEquals(extra, appended.get(appended.size() - 1).getMember());
    }

    @Test
    void reverseTurnsStopsAndWaysAroundButKeepsEachStopTogether() {
        fixture();
        List<RelationMember> reversed = RouteMemberWriter.reverse(stops());
        assertEquals(List.of(c, pc, b, pb, n0, pa, w34, w23, w12, w01), primitives(reversed));
        assertEquals(List.of(w01), primitives(RouteMemberWriter.remove(r.getMembers(), List.of(0, 1, 2, 3, 4, 5, 7, 8, 9))));
    }
}
