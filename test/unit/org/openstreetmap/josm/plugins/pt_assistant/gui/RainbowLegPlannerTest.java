// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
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
import org.openstreetmap.josm.plugins.pt_assistant.gui.RainbowLegPlanner.Piece;
import org.openstreetmap.josm.plugins.pt_assistant.gui.RainbowLegPlanner.RainbowLegPlan;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.spi.preferences.Config;

class RainbowLegPlannerTest {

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

    private Node stop(Node n, String name) {
        n.put("public_transport", "stop_position");
        n.put("bus", "yes");
        n.put("name", name);
        return n;
    }

    private Node platform(double lon, double lat, String name) {
        Node p = new Node(nextId++, 1);
        p.setCoor(new LatLon(51.0 + lat, 4.0 + lon));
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

    private Relation route(String ref, List<OsmPrimitive> stops, Way... ways) {
        Relation r = new Relation(nextId++, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("ref", ref);
        List<RelationMember> members = new ArrayList<>();
        for (OsmPrimitive s : stops) {
            members.add(new RelationMember("stop_position".equals(s.get("public_transport")) ? "stop" : "platform", s));
        }
        for (Way w : ways) {
            members.add(new RelationMember("", w));
        }
        r.setMembers(members);
        ds.addPrimitive(r);
        return r;
    }

    private RainbowLegPlan plan(Relation r, RainbowSegmentStyle style) {
        return RainbowLegPlanner.plan(PtNetwork.build(ds.getRelations()).trip(r), style);
    }

    @Test
    void stopInsideWaySplitsIt() {
        Node n0 = stop(node(0), "A");
        Node n1 = node(0.001);
        Node m = stop(node(0.0015), "B");
        Node n2 = node(0.002);
        Node n3 = stop(node(0.003), "C");
        Relation r = route("1", List.of(n0, m, n3), way(n0, n1), way(n1, m, n2), way(n2, n3));

        List<Piece> pieces = plan(r, RainbowSegmentStyle.OPPOSITE_TO_STOPS).pieces();
        assertEquals(4, pieces.size());
        assertEquals(List.of(n1, m), pieces.get(1).nodes());
        assertEquals(List.of(m, n2), pieces.get(2).nodes());
        assertNotEquals(pieces.get(1).colour(), pieces.get(2).colour());
    }

    @Test
    void oppositeColoursMatchTheOldPlanWhenStopsAreAtJoints() {
        Node n0 = stop(node(0), "A");
        Node n1 = node(0.001);
        Node n2 = stop(node(0.002), "B");
        Node n3 = node(0.003);
        Node n4 = stop(node(0.004), "C");
        Way[] ways = {way(n0, n1), way(n1, n2), way(n2, n3), way(n3, n4)};
        Relation r = route("1", List.of(n0, n2, n4), ways);

        List<Piece> pieces = plan(r, RainbowSegmentStyle.OPPOSITE_TO_STOPS).pieces();
        List<RainbowRouteSegmenter.WayColor> old = RainbowRouteSegmenter.segment(r).ways();
        assertEquals(old.size(), pieces.size());
        for (int i = 0; i < old.size(); i++) {
            assertEquals(old.get(i).color(), pieces.get(i).colour(), "way " + i);
        }
    }

    @Test
    void alternatingChangesWhereAnotherLineJoins() {
        Node n0 = stop(node(0), "A");
        Node n1 = node(0.001);
        Node n2 = node(0.002);
        Node n3 = stop(node(0.003), "B");
        Node b = node(0.0005);
        Way w01 = way(n0, n1);
        Way w12 = way(n1, n2);
        Way w23 = way(n2, n3);
        Relation r = route("1", List.of(n0, n3), w01, w12, w23);
        route("2", List.of(), way(b, n1), w12);

        List<Piece> pieces = plan(r, RainbowSegmentStyle.ALTERNATING).pieces();
        assertEquals(3, pieces.size());
        assertNotEquals(pieces.get(0).colour(), pieces.get(1).colour());
        assertNotEquals(pieces.get(1).colour(), pieces.get(2).colour());
        assertEquals(pieces.get(0).colour(), pieces.get(2).colour());
    }

    @Test
    void gapsUnplacedStopsAndGreyBeforeTheFirstStop() {
        Node n0 = node(0);
        Node n1 = stop(node(0.001), "A");
        Node n2 = node(0.002);
        Node n3 = stop(node(0.003), "B");
        Node far = platform(0.0015, 0.01, "Far away");
        Relation r = route("1", List.of(n1, far, n3), way(n0, n1), way(n2, n3));

        RainbowLegPlan plan = plan(r, RainbowSegmentStyle.OPPOSITE_TO_STOPS);
        assertEquals(1, plan.gaps().size());
        assertEquals(n1, plan.gaps().get(0).end());
        assertEquals(n2, plan.gaps().get(0).start());
        assertEquals(List.of(far), plan.unplaced());
        Color first = plan.pieces().get(0).colour();
        assertEquals(RainbowLegPlanner.UNATTACHED_COLOR, first);
        assertTrue(plan.stops().stream().noneMatch(s -> s.primitive() == far));
    }
}
