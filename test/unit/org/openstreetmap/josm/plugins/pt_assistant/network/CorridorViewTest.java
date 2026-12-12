// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.io.OsmReader;
import org.openstreetmap.josm.plugins.pt_assistant.TestFiles;
import org.openstreetmap.josm.spi.preferences.Config;

class CorridorViewTest {

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    private final DataSet ds = new DataSet();
    private long nextId = 1;

    private Node node(double lon, double lat) {
        Node n = new Node(nextId++, 1);
        n.setCoor(new LatLon(51.0 + lat, 4.0 + lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(Node... nodes) {
        Way w = new Way(nextId++, 1);
        w.setNodes(List.of(nodes));
        w.put("highway", "primary");
        ds.addPrimitive(w);
        return w;
    }

    private Relation route(String ref, String colour, Way... ways) {
        Relation r = new Relation(nextId++, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("ref", ref);
        if (colour != null) {
            r.put("colour", colour);
        }
        List<RelationMember> members = new ArrayList<>();
        for (Way w : ways) {
            members.add(new RelationMember("", w));
        }
        r.setMembers(members);
        ds.addPrimitive(r);
        return r;
    }

    /** a - b - c - d with the middle way drawn the other way round; e branches off at c. */
    @Test
    void orientationKeepsLanesOnOneSideAndOrderIsByRef() {
        Node a = node(0, 0);
        Node b = node(0.001, 0);
        Node c = node(0.002, 0);
        Node d = node(0.003, 0);
        Node e = node(0.003, 0.001);
        Way ab = way(a, b);
        Way cb = way(c, b); // against the corridor
        Way cd = way(c, d);
        Way ce = way(c, e);
        Relation ten = route("10", "#ff0000", ab, cb, cd);
        Relation nine = route("9", "#ff0000", ab, cb, ce); // same colour, separate lane

        PtNetwork net = PtNetwork.build(ds.getRelations());
        CorridorView view = CorridorView.of(net);
        assertSame(view, CorridorView.of(net));

        assertFalse(view.lanes(ab).reversed());
        assertTrue(view.lanes(cb).reversed());
        assertFalse(view.lanes(cd).reversed());

        Line l9 = net.trip(nine).line();
        Line l10 = net.trip(ten).line();
        assertEquals(List.of(l9, l10), view.lanes(ab).lines());
        assertEquals(List.of(l9, l10), view.lanes(cb).lines());
        assertEquals(List.of(l10), view.lanes(cd).lines());
        assertEquals(List.of(l10), view.lanes(cb, Set.of(l10)));
        assertEquals(view.colour(l9), view.colour(l10));
    }

    @Test
    void untaggedLinesGetDistinctColoursAndBadgesOnlyWhereLinesChange() {
        Node a = node(0, 0);
        Node b = node(0.001, 0);
        Node c = node(0.002, 0);
        Node d = node(0.003, 0);
        Node e = node(0.003, 0.001);
        Way ab = way(a, b);
        Way bc = way(b, c);
        Way cd = way(c, d);
        Way ce = way(c, e);
        Relation one = route("1", null, ab, bc, cd);
        Relation oneShort = route("1", null, ab, bc); // a shorter variant of the same line
        Relation two = route("2", null, ab, bc, ce);

        PtNetwork net = PtNetwork.build(ds.getRelations());
        CorridorView view = CorridorView.of(net);
        Line l1 = net.trip(one).line();
        Line l2 = net.trip(two).line();
        assertSame(l1, net.trip(oneShort).line());
        assertNotEquals(view.colour(l1), view.colour(l2));

        Map<Node, List<List<Line>>> anchors = new java.util.HashMap<>();
        view.anchors().forEach(x -> anchors.computeIfAbsent(x.node(), k -> new ArrayList<>()).add(x.lines()));
        // trip starts at a, and at c where 1 and 2 part; none at b
        assertEquals(List.of(List.of(l1, l2)), anchors.get(a));
        assertFalse(anchors.containsKey(b));
        assertTrue(anchors.get(c).contains(List.of(l1)));
        assertTrue(anchors.get(c).contains(List.of(l2)));
    }

    @Test
    void refOrder() {
        assertTrue(CorridorView.compareRefs("9", "10") < 0);
        assertTrue(CorridorView.compareRefs("10", "10a") < 0);
        assertTrue(CorridorView.compareRefs("538", "N1") < 0);
        assertTrue(CorridorView.compareRefs(null, "1") < 0);
    }

    @Test
    void realNetworkIsQuick() throws Exception {
        DataSet data;
        try (InputStream in = TestFiles.class.getResourceAsStream("/map_spoon.osm")) {
            data = in != null ? OsmReader.parseDataSet(in, null)
                : OsmReader.parseDataSet(new java.io.FileInputStream("test/data/map_spoon.osm"), null);
        }
        long start = System.nanoTime();
        PtNetwork net = PtNetwork.build(data.getRelations());
        CorridorView view = CorridorView.of(net);
        long ms = (System.nanoTime() - start) / 1_000_000;
        System.out.println("map_spoon: " + net.trips().size() + " trips, " + view.all().size() + " ways, "
            + view.anchors().size() + " badge anchors in " + ms + " ms");
        assertFalse(view.all().isEmpty());
        assertTrue(ms < 5000, "took " + ms + " ms");
    }
}
