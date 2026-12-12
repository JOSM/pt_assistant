// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.routeexplorer;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.spi.preferences.Config;

class TripNavigatorTest {

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    private final DataSet ds = new DataSet();
    private long nextId = 1;

    private Node node(double lon, String stopName) {
        Node n = new Node(nextId++, 1);
        n.setCoor(new LatLon(51.0, 4.0 + lon));
        if (stopName != null) {
            n.put("public_transport", "stop_position");
            n.put("bus", "yes");
            n.put("name", stopName);
        }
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

    private Relation route(String ref, List<Node> stops, Way... ways) {
        Relation r = new Relation(nextId++, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("ref", ref);
        List<RelationMember> members = new ArrayList<>();
        stops.forEach(s -> members.add(new RelationMember("stop", s)));
        for (Way w : ways) {
            members.add(new RelationMember("", w));
        }
        r.setMembers(members);
        ds.addPrimitive(r);
        return r;
    }

    /** Line 1: A -w0- . -w1- B -w2- . (gap) . -w4- C; line 2 shares w1 and w2. */
    @Test
    void runsLegsAndGaps() {
        Node a = node(0, "A");
        Node x = node(0.001, null);
        Node b = node(0.002, "B");
        Node y = node(0.003, null);
        Node z = node(0.004, null);
        Node c = node(0.005, "C");
        Node q = node(0.0005, null);
        Way w0 = way(a, x);
        Way w1 = way(x, b);
        Way w2 = way(b, y);
        Way w4 = way(z, c);
        Way wq = way(q, x);
        Relation one = route("1", List.of(a, b, c), w0, w1, w2, w4);
        route("2", List.of(b), wq, w1, w2);
        TripNavigator nav = new TripNavigator(PtNetwork.build(ds.getRelations()).trip(one));

        // runs: [w0] [w1 w2] [w4]
        assertEquals(List.of(List.of(w0), List.of(w1, w2), List.of(w4)),
            nav.runs().stream().map(TripNavigator.SegmentRun::ways).toList());
        assertEquals(1, nav.runAt(2));
        // the gap is before w4 (trip way 3)
        assertEquals(List.of(3), nav.gaps());
        assertEquals(3, nav.gapFrom(0, 1));
        assertEquals(-1, nav.gapFrom(3, 1));
        assertEquals(3, nav.gapFrom(Integer.MAX_VALUE, -1));
        // legs A->B, B->C; the second one has the gap
        assertEquals(2, nav.legs().size());
        assertEquals(1, nav.legAt(2));
        assertEquals(true, nav.legs().get(1).gap());
    }
}
