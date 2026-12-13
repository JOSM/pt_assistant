// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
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
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.spi.preferences.Config;

class NetworkLevelsPlannerTest {

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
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

    private Way way(Node... nodes) {
        Way w = new Way(nextId++, 1);
        w.setNodes(List.of(nodes));
        w.put("highway", "residential");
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
            members.add(new RelationMember("stop", s));
        }
        for (Way w : ways) {
            members.add(new RelationMember("", w));
        }
        r.setMembers(members);
        ds.addPrimitive(r);
        return r;
    }

    private Trip trip(Relation r) {
        return PtNetwork.build(ds.getRelations()).trip(r);
    }

    /** a - b - c - d - e; the stop at c is where bc and cd meet. */
    @Test
    void aStopOnTheSplitShowsBothWays() {
        Node a = stop(node(0), "A");
        Node b = node(0.001);
        Node c = stop(node(0.002), "C");
        Node d = node(0.003);
        Node e = stop(node(0.004), "E");
        Way ab = way(a, b);
        Way bc = way(b, c);
        Way cd = way(c, d);
        Way de = way(d, e);
        Relation r = route("1", List.of(a, c, e), ab, bc, cd, de);

        NetworkLevelsPlanner.Plan plan = NetworkLevelsPlanner.plan(trip(r));
        List<NetworkLevelsPlanner.StopSplit> atC = plan.splits().stream()
            .filter(s -> s.visit().node() == c).toList();
        assertEquals(1, atC.size());
        assertSame(bc, atC.get(0).arriving());
        assertSame(cd, atC.get(0).leaving());
        assertEquals(0, atC.get(0).metres(), 0.01);
        assertEquals(2, plan.legs().size());
        assertNotEquals(plan.legs().get(0).colour(), plan.legs().get(1).colour());
    }

    /** The stop is ~14 m before the end of bc: the split there counts; ~56 m away it does not. */
    @Test
    void aSplitNearTheStopCountsAndOneFurtherAwayDoesNot() {
        Node a = stop(node(0), "A");
        Node b = node(0.001);
        Node near = stop(node(0.0018), "Near");
        Node c = node(0.002);
        Node mid = stop(node(0.0025), "Mid");
        Node d = node(0.003);
        Node e = stop(node(0.004), "E");
        Way ab = way(a, b);
        Way bc = way(b, near, c);
        Way cd = way(c, mid, d);
        Way de = way(d, e);
        Relation r = route("1", List.of(a, near, mid, e), ab, bc, cd, de);

        NetworkLevelsPlanner.Plan plan = NetworkLevelsPlanner.plan(trip(r));
        NetworkLevelsPlanner.StopSplit s = plan.splits().stream().filter(x -> x.visit().node() == near)
            .findFirst().orElseThrow();
        assertSame(bc, s.arriving());
        assertSame(cd, s.leaving());
        assertSame(c, s.split());
        assertTrue(s.metres() > 10 && s.metres() < 20, String.valueOf(s.metres()));
        assertTrue(plan.splits().stream().noneMatch(x -> x.visit().node() == mid));
    }

    /** Route 1 runs a-b-x-c-d, route 2 only b-x-c: three segments along route 1, with ticks at b and c. */
    @Test
    void segmentsChangeWhereAnotherRouteJoinsOrLeaves() {
        Node a = stop(node(0), "A");
        Node b = stop(node(0.001), "B");
        Node x = node(0.0015);
        Node c = stop(node(0.002), "C");
        Node d = stop(node(0.003), "D");
        Way ab = way(a, b);
        Way bx = way(b, x);
        Way xc = way(x, c);
        Way cd = way(c, d);
        Relation r1 = route("1", List.of(a, d), ab, bx, xc, cd);
        route("2", List.of(b, c), bx, xc);

        NetworkLevelsPlanner.Plan plan = NetworkLevelsPlanner.plan(trip(r1));
        assertEquals(3, plan.segments().size());
        assertEquals(List.of(b, c), plan.segmentEnds().stream().map(NetworkLevelsPlanner.SegmentEnd::at).toList());
        assertEquals(3, plan.segments().stream().map(NetworkLevelsPlanner.SegmentPiece::colour).distinct().count());
    }

    @Test
    void aStopVisitedTwiceIsMarkedOnceWithBothNumbers() {
        Node a = stop(node(0), "A");
        Node b = node(0.001);
        Way ab = way(a, b);
        Way ba = way(b, a);
        Relation r = route("1", List.of(a, a), ab, ba);

        NetworkLevelsPlanner.Plan plan = NetworkLevelsPlanner.plan(trip(r));
        assertEquals(1, plan.stops().size());
        assertEquals(List.of(1, 2), plan.stops().get(0).visits());
    }
}
